Three.js 0.187.0, MIT licence (LICENSE in this folder).

Source: https://registry.npmjs.org/three/-/three-0.187.0.tgz (npm package `three`), copied unchanged:

- `three.module.js` and `three.core.js` from `build/`
- `OrbitControls.js` from `examples/jsm/controls/`

`index.html` maps `three` and `three/addons/` to this folder with an import map, so the page loads nothing from a CDN. To upgrade, add a new version folder and change the paths in the import map.
