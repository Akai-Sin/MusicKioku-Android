pub fn estimate_bpm_from_flux(flux: &[f32], window_ms: u32) -> Option<f32> {
    if flux.len() < 32 || window_ms == 0 {
        return None;
    }
    let min_lag = (60_000.0 / (180.0 * window_ms as f32)).round() as usize;
    let max_lag = (60_000.0 / (65.0 * window_ms as f32)).round() as usize;
    let min_lag = min_lag.max(2);
    let max_lag = max_lag.min(flux.len() / 2);
    if max_lag <= min_lag {
        return None;
    }

    let mean = flux.iter().copied().sum::<f32>() / flux.len() as f32;
    let centered: Vec<f32> = flux.iter().map(|v| (*v - mean).max(0.0)).collect();
    let total_energy: f32 = centered.iter().map(|v| v * v).sum();
    if total_energy <= 1e-9 {
        return None;
    }

    let mut best_lag = 0usize;
    let mut best_score = 0.0f32;
    for lag in min_lag..=max_lag {
        let mut dot = 0.0f32;
        let count = centered.len() - lag;
        for i in 0..count {
            dot += centered[i] * centered[i + lag];
        }
        let norm = dot / total_energy;
        if norm > best_score {
            best_score = norm;
            best_lag = lag;
        }
    }

    if best_lag == 0 || best_score < 0.14 {
        return None;
    }
    let mut bpm = 60_000.0 / (best_lag as f32 * window_ms as f32);
    while bpm < 75.0 {
        bpm *= 2.0;
    }
    while bpm > 175.0 {
        bpm *= 0.5;
    }
    Some(bpm)
}

pub fn automix_transition_ms(base_ms: u32, natural_fade_ms: u32, bpm: Option<f32>) -> u32 {
    let target = base_ms.clamp(3500, 9500) as f32;
    if natural_fade_ms >= 4200 {
        // Track already fades smoothly: blend quicker so energy stays buoyant.
        return natural_fade_ms.clamp(3500, 4800);
    }
    if let Some(bpm) = bpm.filter(|&b| (65.0..=180.0).contains(&b)) {
        let beat_ms = 60_000.0 / bpm;
        let mut best_ms = target;
        let mut best_dist = f32::MAX;
        for beats in [4.0f32, 8.0, 12.0, 16.0] {
            let cand = beats * beat_ms;
            if (3800.0..=9500.0).contains(&cand) {
                let d = (cand - target).abs();
                if d < best_dist {
                    best_dist = d;
                    best_ms = cand;
                }
            }
        }
        return best_ms.round().clamp(3500.0, 9500.0) as u32;
    }
    target.round().clamp(4000.0, 8000.0) as u32
}
