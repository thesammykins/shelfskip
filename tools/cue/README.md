# Shelfskip Cue 1.0

Agents draw the type and icons here. People can annotate the artwork or ask for changes. A Keep vote approves only the artwork.

## In the Shelfskip repository

Gradle builds Android and Quest from the checked-in fonts and vector paths. No Node installation or font download is needed to build the apps. The five TrueType files live in `core/designsystem/src/main/res/font` and the matching SVGs in `tools/cue/svg`. The app keeps spoken labels in `PlayerIcons` so a change to a drawing won't rename a control.

`tools/cue/example.html` is an offline review page with the complete editor and exports embedded. Save it as `index.html` and follow the instructions at the top of its source to recover the ZIP without a checkout. If you already have the ZIP, skip to **Rebuild in an empty directory**.

From `tools/cue` in a checkout, start with `node studio.js build out --source project.json` to get the same files as the ZIP. Use a fresh output directory. After reviewing a revision built in `edited`, update the source and exports together:

```sh
node verify.js edited --render
node pack.js edited publication
cp edited/project.json project.json
cp publication/studio.html example.html
node bundle.js
node bundle.js --check
```

`bundle.js` writes the app fonts, `CuePaths.kt` and the SVGs. `--check` compares them with the source without writing. To use a new icon in the app, map its path and spoken name in `PlayerIcons.kt`. Run `./gradlew verify` at the repository root and render the affected screens. Keep scratch directories out of Git.

## Rebuild in an empty directory

Node 18+ and its standard library build all assets. Run these from the extracted folder. `studio.js` and `verify.js` report JSON and exit nonzero on failure. Choose new directories for each build. No checkout, package installation, platform fonts or network access is required to compile.

```sh
node studio.js build next --source out/project.json
node verify.js next
diff -qr out next
node studio.js inspect glyphs '1' --source next/project.json
node studio.js inspect icons back-10 --source next/project.json
node studio.js coverage 'Low Tide · 1:11:40 · 日本語 · العربية' --source next/project.json
```

`out/project.json` is the editable snapshot behind the page. Start a revision from it, not from the historical baseline. Run `node studio.js build edited --source out/project.json patch.json` with one or more ordered patch paths. `add` requires a new key. `replace` requires an existing key and the whole replacement record. Read back the record with `inspect`, which accepts the same source and patch list. Example format for an adjustment:

```json
{"replace":{"glyphs":{"±":{"advance":598,"d":".92 M114 309 L484 309 M299 124 L299 494 M104 665 L494 665"}}}}
```

## Replay the extension

```sh
node studio.js build before --base
node studio.js coverage '±100 ms' --base
node studio.js build after --base delay.json
node studio.js coverage '±100 ms' --base delay.json
node verify.js before --render
node verify.js after --render
```

`letters.js` and `symbols.js` describe the original 245 characters and 80 icons. `delay.json` adds ± (U+00B1) in all five weights and `audio-delay` as SVG and VectorDrawable. Compare `before/specimen.html` and `after/specimen.html` in a browser. Only the second proof has both drawings. The delay row is a drawing exercise, not a proposal to add a player setting. The default build without `--source` or `--base` replays this patch.

## Draw in Cue coordinates

- The source has `version: 1`, `glyphs` keyed by one printable BMP character and `icons` keyed by lowercase slugs. Use `{advance,d}` for a glyph and `{label,d}` for an icon. The label is its accessible name. Use a separate translated content description on Android. The tool escapes the SVG label and exports a label map.
- Each line in `d` starts with a pen width or `F` for a solid. Paths use absolute `M x y`, `L x y`, `Q cx cy x y`, `C ax ay bx by x y` and `Z`. Repeat every command. A lone pen `M` draws a dot. Close every solid with `Z`; reverse its inner loop for a hole. `cue.js` expands the pen with one broad and one tight corner, fits quadratic contours to the two edges and writes TrueType tables and nonzero-fill paths. No font files or external icon paths are inputs.
- Glyphs use 1,000 units per em, y down. Baseline 720, cap centre line 70, straight stems end around 670. Start with a width of 1, equivalent to 90, 103, 117, 132 and 147 units at weights 400 through 800. Compare `O`, `e`, `I`, `l` and `1`: short straight sides, open counters and distinct ends. Use the 625-unit digit cell for timecodes. All ten digits must share an advance. No kerning, hinting, combining-mark positioning or complex shaping tables are generated. Use precomposed NFC text and leave unsupported scripts to the platform. Coverage reports normalized code points, not available system fonts.
- Icons use a 24 × 24 square, y down. Start at 2.15 units, let a shoulder turn more slowly than the opposite corner, and leave space for the pen at the edge. Use `transform(d, ([x,y]) => [24-x,y], 1, true)` from `cue.js` for a mirrored icon. Use `currentColor` for inline SVG and apply a tint to the black Android paths.
- Seek numbers are paths, independent of the font. Mirror only the arrow. Check 5, 10 and 30 in both directions at 16, 18, 22 and 32 px. Keep the zero open and leave clear space between the digits and around both ends of the arrow.

## Check and publish a revision

`node verify.js edited` checks each file against the saved project, decodes actual font tables, verifies checksums, glyph IDs, nonempty outlines and fixed digit widths, and rejects duplicate icon shapes. `--render` also uses a local `agent-browser` with Chromium on PATH. The offline specimen uses the browser's font loader, text measurements and pixel reads for all non-space characters, and rasterizes each icon at 18 and 32 px. Its `#report` contains JSON and gets `data-ready=pass` on success. A nonempty image does not establish legibility. Inspect the individual changed strokes, timecodes and scaled layouts. Verify actual script choices with Chromium's `CSS.getPlatformFontsForNode` on `#delay` and `bdi[lang]` when the platform changes.

`node pack.js edited publication` regenerates the single-file Space page `studio.html`, the agent bundle `cue.zip` and the annotation deck `review.html`. Add `--small` for a compact inline deck if FontTools' `pyftsubset` with Brotli is on PATH. This optional step compresses only the preview fonts. The complete TrueType files stay in the page and bundle. When changing the deck's text, check its subset text in `pack.js`. Keep the named review assets or update the templates to match. The bundle includes the new `out/project.json`; use `--source out/project.json` after extraction. Publish the page and inline visual in place after checking them offline. Do not put authoring or export controls on the human surface.

To request feedback on changed drawings only, pass exact `data-label` values from `review.html`. For example, `node pack.js out seek-proof --small '10 in the player' 'Seek numerals'` limits the vote to two cards. The archive retains all templates. A pin on an icon includes its ID and the rendered size in CSS pixels.

The reference labels come from Shelfskip's main navigation, player dock, Home previews and demo. TV uses 960 × 540 layout units and the lower 5% safe area. The 55-inch example at 3 m appears at the same angle as 203 mm at 50 cm. This is a size simulation, not device testing. Text scaling is linear. Desktop examples use 12/13 px labels, phone 14/21/28 px, and the media timeline uses tabular digits.

The Cue tools, original drawings and exports share Shelfskip's GPL-3.0-or-later licence. Demo images: Orion Nebula (PIA01322), NASA/JPL-Caltech/STScI; Earth and Moon (PIA00342), NASA/JPL/USGS; Galactic centre (PIA03653), NASA/JPL-Caltech.
