# Third-Party Notices

GlassDeck incorporates, builds upon, or connects to the following open-source projects, typefaces, and public data services. We gratefully acknowledge their authors and contributors.

## Open-Source Projects

### 1. firetv-glass-launcher
- **Author / Repository:** [`ivantrj/firetv-glass-launcher`](https://github.com/ivantrj/firetv-glass-launcher)
- **License:** MIT License
- **Usage:** Original frosted-glass Fire TV launcher foundation, core UI architecture, wallpaper/dock layout, and accessibility-service scaffolding (original Java package namespace `com.ivantrj.glasslauncher`).

### 2. CleanYourTV
- **Author / Repository:** [`Gathin23/cleanyourtv`](https://github.com/Gathin23/cleanyourtv)
- **License:** MIT License
- **Usage:** Architecture inspiration and compatible components/catalog design for the built-in Store, community Themes, and on-demand Add-ons ecosystem.

## Typefaces

### 3. Outfit Font Family
- **Copyright:** Copyright 2021 The Outfit Project Authors ([Outfitio/Outfit-Fonts](https://github.com/Outfitio/Outfit-Fonts))
- **License:** SIL Open Font License, Version 1.1 (`SIL OFL 1.1`)
- **Usage:** Bundled typeface asset located at `app/src/main/assets/fonts/Outfit.ttf`.
- **Full License Text:** See [`FONT-LICENSE-OFL.txt`](FONT-LICENSE-OFL.txt) (and [`app/src/main/assets/fonts/OFL.txt`](app/src/main/assets/fonts/OFL.txt)).

## Libraries

### 4. AndroidX RecyclerView
- **Artifact:** `androidx.recyclerview:recyclerview:1.3.2`
- **Copyright:** The Android Open Source Project
- **License:** Apache License 2.0
- **Usage:** Grid, dock, catalog, and list rendering components.

## Data Services & APIs

### 5. Open-Meteo
- **Website:** [https://open-meteo.com/](https://open-meteo.com/)
- **License:** Creative Commons Attribution 4.0 International (`CC BY 4.0`)
- **Usage:** Live weather forecast, air quality index (`us_aqi`), and geocoding API integration for the optional Weather module (`mod_weather`). No API key is bundled or required.

### 6. GeoNames
- **Website:** [https://www.geonames.org/](https://www.geonames.org/)
- **License:** Creative Commons Attribution 4.0 International (`CC BY 4.0`)
- **Usage:** Location geocoding database used via Open-Meteo's geocoding API when searching or selecting a custom weather city.

---

> GlassDeck itself is distributed under the **GNU General Public License v3.0 (GPL-3.0)**. See [`LICENSE`](LICENSE) for full terms. Third-party components retain their respective original licenses as listed above.
