package io.github.akaisin.musickioku

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ExtensionSettingsTest{
    @get:Rule val temp=TemporaryFolder()
    private fun install(archives:ExtensionArchiveStore,id:String="audio.example",settings:String=DEFS):ExtensionArchiveStore.Entry{
        val bytes=ByteArrayOutputStream()
        ZipOutputStream(bytes).use{zip->
            for((name,value) in listOf("manifest.json" to """{"id":"$id","name":"Example","settings":$settings}""","main.js" to "42")){
                zip.putNextEntry(ZipEntry(name));zip.write(value.toByteArray());zip.closeEntry()
            }
        }
        return archives.install(ExtensionPackage.prepare(ByteArrayInputStream(bytes.toByteArray())))
    }
    @Test fun desktopDefaultsAndUnsupportedSettings(){
        val archives=ExtensionArchiveStore(temp.newFolder())
        val entry=install(archives)
        val editor=ExtensionSettings(temp.newFolder(),archives).open(entry)
        assertEquals(mapOf("enabled" to "true","quality" to "high","name" to "","amount" to "12"),editor.values)
        assertFalse(editor.definitions.first{it.key=="token"}.supported)
        assertFalse(editor.definitions.first{it.key=="verify"}.supported)
    }
    @Test fun saveReopenAndRejectStaleDraft(){
        val archives=ExtensionArchiveStore(temp.newFolder())
        val entry=install(archives)
        val root=temp.newFolder()
        val store=ExtensionSettings(root,archives)
        val editor=store.open(entry)
        assertTrue(store.save(editor,editor.values+("quality" to "low")))
        assertEquals("low",ExtensionSettings(root,archives).open(entry).values["quality"])
        assertFalse(store.save(editor,editor.values))
        val current=store.open(entry)
        assertTrue(runCatching{store.save(current,current.values+("quality" to "unknown"))}.isFailure)
        assertTrue(runCatching{store.save(current,current.values+("token" to "secret"))}.isFailure)
        assertTrue(runCatching{store.save(current,current.values+("amount" to "NaN"))}.isFailure)
        assertEquals("low",store.open(entry).values["quality"])
    }
    @Test fun isolationAndRemoval(){
        val archives=ExtensionArchiveStore(temp.newFolder())
        val a=install(archives)
        val b=install(archives,"audio.other")
        val store=ExtensionSettings(temp.newFolder(),archives)
        val editor=store.open(a)
        assertTrue(store.save(editor,editor.values+("name" to "Private")))
        assertEquals("",store.open(b).values["name"])
        assertTrue(store.clear(a))
        assertEquals("",store.open(a).values["name"])
        archives.remove(a.fileName)
        assertTrue(runCatching{store.save(editor,editor.values)}.isFailure)
    }
    @Test fun diagnosticSnapshotIncludesOnlySupportedTypedValues(){
        val archives=ExtensionArchiveStore(temp.newFolder())
        val entry=install(archives)
        val store=ExtensionSettings(temp.newFolder(),archives)
        val initial=org.json.JSONObject(store.diagnosticSnapshot(entry))
        assertEquals(true,initial.opt("enabled"))
        assertEquals("12",initial.opt("amount"))
        assertEquals("high",initial.opt("quality"))
        assertFalse(initial.has("token"))
        assertFalse(initial.has("verify"))
        val editor=store.open(entry)
        assertTrue(store.save(editor,editor.values+("quality" to "low")))
        val next=org.json.JSONObject(store.diagnosticSnapshot(entry))
        assertEquals("low",next.getString("quality"))
        assertFalse(next.has("token"))
    }
    @Test fun diagnosticWriteChecksSchemaAndOriginalRevision(){
        val archives=ExtensionArchiveStore(temp.newFolder())
        val entry=install(archives)
        val store=ExtensionSettings(temp.newFolder(),archives)
        val base=store.open(entry)
        val staged=org.json.JSONObject(store.diagnosticSnapshot(base)).put("quality","low")
        assertTrue(store.commitDiagnostic(base,staged.toString()))
        assertEquals("low",store.open(entry).values["quality"])
        assertFalse(store.commitDiagnostic(base,staged.toString()))
        val current=store.open(entry)
        for(bad in listOf(
            org.json.JSONObject(staged.toString()).put("enabled","false").toString(),
            org.json.JSONObject(staged.toString()).put("quality","other").toString(),
            org.json.JSONObject(staged.toString()).put("token","x").toString(),
            org.json.JSONObject(staged.toString()).put("name",org.json.JSONObject()).toString()
        )){
            assertTrue(runCatching{store.commitDiagnostic(current,bad)}.isFailure)
        }
        assertEquals("low",store.open(entry).values["quality"])
    }
    @Test fun settingEventsUseOnlyDeclaredSavedValues(){
        val archives=ExtensionArchiveStore(temp.newFolder())
        val entry=install(archives)
        val store=ExtensionSettings(temp.newFolder(),archives)
        val editor=store.open(entry)
        val toggle=org.json.JSONObject(store.diagnosticEvent(editor,"enabled"))
        assertEquals("enabled",toggle.getString("key"))
        assertEquals(true,toggle.opt("value"))
        assertFalse(toggle.getBoolean("pressed"))
        val button=org.json.JSONObject(store.diagnosticEvent(editor,"verify"))
        assertTrue(button.getBoolean("pressed"))
        assertTrue(button.isNull("value"))
        assertTrue(runCatching{store.diagnosticEvent(editor,"token")}.isFailure)
        assertTrue(runCatching{store.diagnosticEvent(editor,"missing")}.isFailure)
        assertTrue(store.save(editor,editor.values+("quality" to "low")))
        assertEquals("low",org.json.JSONObject(store.diagnosticEvent(store.open(entry),"quality")).getString("value"))
    }
    @Test fun malformedDefaultsCannotBeConfigured(){
        val archives=ExtensionArchiveStore(temp.newFolder())
        val entry=install(archives,settings="""[{"key":"quality","type":"choice","label":"Quality","options":["high"],"default":"other"}]""")
        assertTrue(runCatching{ExtensionSettings(temp.newFolder(),archives).open(entry)}.isFailure)
    }
    companion object{
        private const val DEFS="""[
            {"key":"enabled","type":"toggle","label":"Enabled","default":true},
            {"key":"quality","type":"choice","label":"Quality","options":["high","low"]},
            {"key":"name","type":"text","label":"Name"},
            {"key":"amount","type":"number","label":"Amount","default":12},
            {"key":"token","type":"secret","label":"Token"},
            {"key":"verify","type":"button","label":"Verify"}
        ]"""
    }
}
