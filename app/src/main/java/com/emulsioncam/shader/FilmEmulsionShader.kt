package com.emulsioncam.shader

object FilmEmulsionShader {

    const val VERTEX_SHADER = """#version 300 es
        in vec4 aPosition;
        in vec2 aTexCoord;
        out vec2 vTexCoord;
        void main() {
            gl_Position = aPosition;
            vTexCoord = aTexCoord;
        }
    """

    const val FRAGMENT_SHADER = """#version 300 es
        #extension GL_OES_EGL_image_external_essl3 : require
        precision highp float;

        in vec2 vTexCoord;
        out vec4 fragColor;

        uniform samplerExternalOES uCameraTex;
        uniform vec2 uResolution;
        uniform float uTime;

        // 0 = CINE 800T, 1 = VISION3 500T, 2 = PORTRA 400, 3 = TRI-X 400, 4 = KODACHROME 64
        uniform int uStock;

        // Emulsion sliders (normalized 0.0 - 1.0 unless noted)
        uniform float uGrainSize;       // 0.5 - 2.5 (35mm default ~1.0)
        uniform float uCrystalDensity;  // 0.2 - 1.0
        uniform float uHalationSpread;  // 0.0 - 1.0 (maps to mm scatter)
        uniform float uEmulsionBlur;    // 0.0 - 1.0
        uniform float uChemicalDev;     // 0.5 - 1.5 (contrast/gamma push)
        uniform float uIsoNorm;         // ISO / 800.0
        uniform float uEvOffset;        // Exposure bias in EV

        // Fast hash for PowerVR ALU (avoids texture fetch bottlenecks)
        float hash21(vec2 p) {
            p = fract(p * vec2(234.34, 435.345));
            p += dot(p, p + 34.23);
            return fract(p.x * p.y);
        }

        // Dual-layer value noise to simulate overlapping silver halide crystal clumps
        float crystalLayer(vec2 uv, float scale, float seed) {
            vec2 gv = uv * scale + seed;
            vec2 id = floor(gv);
            vec2 f = fract(gv);
            f = f * f * (3.0 - 2.0 * f);

            float a = hash21(id);
            float b = hash21(id + vec2(1.0, 0.0));
            float c = hash21(id + vec2(0.0, 1.0));
            float d = hash21(id + vec2(1.0, 1.0));

            return mix(mix(a, b, f.x), mix(c, d, f.x), f.y);
        }

        // Cheap 9-tap radial sample for red-layer halation + emulsion softness
        vec3 sampleHalation(vec2 uv, vec2 texel, float spreadPx, float blurPx) {
            vec3 acc = vec3(0.0);
            float total = 0.0;
            vec2 dirs[8] = vec2[8](
                vec2(1.0, 0.0), vec2(-1.0, 0.0), vec2(0.0, 1.0), vec2(0.0, -1.0),
                vec2(0.707, 0.707), vec2(-0.707, 0.707), vec2(0.707, -0.707), vec2(-0.707, -0.707)
            );
            for (int i = 0; i < 8; i++) {
                vec3 s = texture(uCameraTex, uv + dirs[i] * texel * spreadPx).rgb;
                float lum = dot(s, vec3(0.2126, 0.7152, 0.0722));
                // Highlights above threshold scatter back into red/orange emulsion layer
                float mask = smoothstep(0.62, 1.0, lum);
                acc += s * mask;
                total += 1.0;
            }
            vec3 soft = texture(uCameraTex, uv + vec2(texel.x, texel.y) * blurPx).rgb;
            return (acc / total) + soft * 0.12;
        }

        vec3 applyFilmStock(vec3 c, int stock) {
            if (stock == 0) {
                // CINE 800T (Tungsten): cool cyan shadows, warm tungsten highlights
                vec3 shadows = vec3(0.90, 0.98, 1.08);
                vec3 highs   = vec3(1.08, 1.00, 0.91);
                float l = dot(c, vec3(0.299, 0.587, 0.114));
                return c * mix(shadows, highs, smoothstep(0.15, 0.85, l));
            } else if (stock == 1) {
                // VISION3 500T: richer midtones, softer highlight roll-off
                return pow(max(c, 0.0), vec3(0.96, 0.99, 1.04)) * vec3(1.02, 1.0, 0.97);
            } else if (stock == 2) {
                // PORTRA 400: warm golden skin tones, lifted shadows
                c = mix(vec3(0.03), c, 0.96);
                return c * vec3(1.05, 1.01, 0.95);
            } else if (stock == 3) {
                // TRI-X 400 (B&W): punchy monochrome curve
                float bw = dot(c, vec3(0.25, 0.62, 0.13));
                bw = smoothstep(0.04, 0.96, bw);
                return vec3(bw);
            } else {
                // KODACHROME 64: saturated reds/yellows, deep crisp shadows
                float l = dot(c, vec3(0.299, 0.587, 0.114));
                c = mix(vec3(l), c, 1.18);
                return pow(max(c, 0.0), vec3(1.04)) * vec3(1.04, 1.0, 0.94);
            }
        }

        void main() {
            vec2 texel = 1.0 / uResolution;
            vec3 base = texture(uCameraTex, vTexCoord).rgb;

            // Apply manual EV bias
            base *= pow(2.0, uEvOffset);

            // Halation scatter (strongest on CINE 800T & VISION3 500T)
            float spreadPx = mix(2.0, 18.0, uHalationSpread);
            float blurPx   = mix(0.0, 2.5, uEmulsionBlur);
            vec3 haloRaw   = sampleHalation(vTexCoord, texel, spreadPx, blurPx);

            float halationWeight = (uStock == 0) ? 0.55 : (uStock == 1 ? 0.30 : (uStock == 3 ? 0.0 : 0.15));
            vec3 halationTint = vec3(1.0, 0.24, 0.06); // Remjet-removed red-orange scatter
            vec3 col = mix(base, haloRaw, uEmulsionBlur * 0.22);
            col += haloRaw * halationTint * uHalationSpread * halationWeight;

            // Chemical Development (S-curve toe/shoulder + color stock matrix)
            col = applyFilmStock(col, uStock);
            col = clamp(col, 0.0, 1.0);
            col = mix(col, col * col * (3.0 - 2.0 * col), clamp((uChemicalDev - 0.5), 0.0, 1.0));

            // Silver Halide Crystal Grain (clumped high/mid/fine layers, weighted to midtones)
            float luma = dot(col, vec3(0.2126, 0.7152, 0.0722));
            float midWeight = 1.0 - abs(luma * 2.0 - 1.0);
            float grainScale = mix(950.0, 320.0, clamp((uGrainSize - 0.5) / 2.0, 0.0, 1.0));
            float seed = floor(uTime * 24.0) * 1.37; // 24fps film gate refresh

            float fine   = crystalLayer(vTexCoord, grainScale * 1.7, seed);
            float clump  = crystalLayer(vTexCoord, grainScale * 0.65, seed + 17.3);
            float grain  = ((fine * 0.6 + clump * 0.4) - 0.5);

            float strength = (0.045 + 0.095 * uCrystalDensity) * clamp(uIsoNorm, 0.5, 2.0);
            if (uStock == 3) strength *= 1.35; // TRI-X grittier grain
            col += grain * strength * (0.45 + 0.55 * midWeight);

            fragColor = vec4(clamp(col, 0.0, 1.0), 1.0);
        }
    """
}
