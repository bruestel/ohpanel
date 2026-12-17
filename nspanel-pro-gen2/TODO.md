# NSPanel Pro: to do

- **One language file for both web interfaces.** The labels, notes and choices of the ESP32's web interface
  (`www/index.html`) and the NSPanel Pro's (`nspanel-pro-gen2/android/web`) are to read the same. So far they are
  copied by hand and can drift apart. Both should take them from one shared file, perhaps later in several
  languages, like the panel's own texts in `components/app_display/texts.json`.

- **Swiping between pages smoother, the first generation above all.** Done so far, measured per swipe frame
  (median, `dumpsys gfxinfo net.bruestel.ohpanel framestats`): OHpanel compiles itself fully ("speed", SelfCompile; as
  installed half of it ran interpreted): Gen2 17 -> 13 ms, Gen1 27 -> 18 ms, composing Gen1 7.6 -> 2.5 ms. The weather
  icon at 15 frames a second instead of 60. Tried without effect: the clock's tick read only where shown (kept: less
  work at rest). Tried and worse: the pager's neighbours not kept composed (prefetch instead), composing twice as long.
  Left: issuing the draw commands takes 4 to 5 ms a frame on both (RenderThread), and now and then a frame composes
  10 to 12 ms. Next to try:
  1. Fewer draw operations: what a page draws as many small texts and icons (TextAt, IconAt) measured and drawn in
     one Canvas per block, the static parts of a page kept in a layer (graphicsLayer) while it moves.
  2. If still needed: the page and its neighbour held as pictures while a swipe lasts, only these two moved (as
     launchers do); the content may not change meanwhile.
  A renderer of its own (Canvas, as the ESP32's engine), OpenGL or a WebView: not worth it.
