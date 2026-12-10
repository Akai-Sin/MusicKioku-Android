package io.github.akaisin.musickioku

import android.content.Context
import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.TransferListener

/** Cache hits use the immutable full-file snapshot; misses use original URI.
 * Never cache HTTP/HLS/network sources, credentials or partially read files. */
@UnstableApi
class PreloadSourceFactory(context:Context,private val memory:PreloadMemory):DataSource.Factory{
    private val upstream=DefaultDataSource.Factory(context.applicationContext)
    override fun createDataSource():DataSource=object:DataSource{
        private val listeners=mutableListOf<TransferListener>()
        private var delegate:DataSource?=null
        private var lease:PreloadMemory.Lease?=null
        override fun addTransferListener(transferListener:TransferListener){
            if(transferListener !in listeners){listeners.add(transferListener);delegate?.addTransferListener(transferListener)}
        }
        override fun open(dataSpec:DataSpec):Long{
            check(delegate==null)
            lease=if(dataSpec.uri.scheme=="content" && dataSpec.httpMethod==DataSpec.HTTP_METHOD_GET &&
                dataSpec.httpBody==null && dataSpec.uriPositionOffset==0L)
                memory.acquire(dataSpec.uri.toString()) else null
            val ds=lease?.let{ByteArrayDataSource(it.bytes)}?:upstream.createDataSource()
            delegate=ds
            listeners.forEach{ds.addTransferListener(it)}
            try{return ds.open(dataSpec)}catch(e:Exception){runCatching{close()};throw e}
        }
        override fun read(buffer:ByteArray,offset:Int,length:Int):Int=checkNotNull(delegate).read(buffer,offset,length)
        override fun getUri():Uri?=delegate?.uri
        override fun getResponseHeaders():Map<String,List<String>> = delegate?.responseHeaders.orEmpty()
        override fun close(){
            try{delegate?.close()}finally{delegate=null;lease?.close();lease=null}
        }
    }
}
