# OpenReader

Android app that opens PDF files and Microsoft Office documents — `.pdf`, `.docx`, `.xlsx`, `.pptx` and the legacy `.doc`, `.xls`, `.ppt` — with no third-party libraries (no Apache POI).

- **Viewer**: each Office file is parsed from its OOXML package (own lightweight parser) into HTML and shown in a WebView (JavaScript disabled) with pinch-zoom. Pages and slides keep their real size and break where the document does, to stay close to the original.
  - Word: styles (with inheritance), theme fonts, numbering, tables (borders, shading, merges, table styles), headers/footers, footnotes, images, text boxes, hyperlinks, page size and margins.
  - Excel: every sheet with cell styles (fonts, fills, borders, alignment), number/date/percent/currency formats, column widths, merged cells, hidden rows/columns.
  - PowerPoint: slide/layout/master inheritance, theme colours and fonts, placeholders, bullets, shapes, pictures with cropping, tables, groups, speaker notes.
  - Fonts: Calibri, Cambria, Arial, Times New Roman and Courier New are replaced by bundled metric-compatible fonts (Carlito, Caladea, Liberation; SIL OFL) so line breaks match.
- **PDF**: pages are drawn by Android's own `PdfRenderer` in a native view with pinch and double-tap zoom (redrawn at the exact zoom, so text stays sharp), a handle to move through long documents, page number, and dark mode for documents (pictures are inverted too). *Export PDF* sends the file to the system print dialog; Android rescales pages to the chosen paper size and can crop the edge of rotated pages, so the result isn't an exact copy. Text selection, search, links and password-protected PDFs aren't supported.
- **Export to PDF**: toolbar action opens the system print dialog; choose *Save as PDF*.
  - Charts (bar/column, line, area, pie/doughnut, scatter, radar, stock, plus waterfall, funnel, treemap, sunburst, box & whisker and histogram) in Word, Excel and PowerPoint, drawn as SVG from the chart data; SmartArt via its cached drawing; EMF/WMF images converted to SVG; tracked changes shown as insertions/deletions; spreadsheet formulas without a stored result are calculated (common functions).
- **Settings** (overflow menu): light/dark/system theme, dark mode for documents, language (follows the device language by default; English, Spanish, Catalan, French, German, Italian, Portuguese, Russian, Chinese, Japanese), link to the source repository and a donation link (paypal.me/elraro).
- Word documents are paginated on the device: pages end where Word recorded a break, and longer pages are split by measuring the rendered content (tables row by row). Page counts can differ slightly from Word's.
- Known gaps: Word-exact page counts (pages are laid out with the bundled metric-compatible fonts, not Word's own engine; Export PDF prints on a page of the document's own size without margins, so the printed page count equals the on-screen count shown under the title — 12 and 12 in the emulator test — unless another paper size is chosen in the print dialog); SmartArt without a stored drawing (shown as rows of boxes by depth, not the real layout); spreadsheet functions beyond the ~230 supported (shown as #NAME?); Mac PICT pictures other than ones embedding a JPEG/PNG or using the PackBits/DirectBits bitmap opcodes (the bitmap decoder is covered only by a PICT I generated from the spec, not by a file from a real Mac app); `.doc`/`.ppt` preset shapes that store no outline geometry and aren't among the rectangles, ellipses, rounded rectangles, common polygons, stars and the heart (shapes that do store their geometry, such as freeforms, org-chart boxes and connectors, are drawn from it).
- Opens files from the in-app picker or from other apps (`ACTION_VIEW`).
- Legacy formats (OLE2) are read by a built-in parser. `.xls` keeps cell fonts, colours, fills, borders, alignment, widths and merges; `.doc` keeps styles, fonts, sizes, colours, alignment, spacing, bullets and numbering, headers/footers, footnotes, inline and floating pictures (JPEG/PNG/DIB/EMF/WMF), WordArt text, simple filled shapes, text boxes, tables and page setup; `.ppt` is drawn slide by slide with shape positions, fills, lines, common auto shapes, pictures, formatted text, speaker notes and master placeholders, following the newest edit so earlier versions of a slide don't appear. Old `.ppt` files that keep edit history may show earlier slide versions. Password-protected files are rejected.

## Build

```
./gradlew assembleDebug      # app/build/outputs/apk/debug/
./gradlew testDebugUnitTest
```

GitHub Actions (`.github/workflows/build.yml`) runs tests, builds the debug APK and uploads it as an artifact.
