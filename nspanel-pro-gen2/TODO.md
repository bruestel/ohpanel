# NSPanel Pro: to do

- **One language file for both web interfaces.** The labels, notes and choices of the ESP32's web interface
  (`www/index.html`) and the NSPanel Pro's (`nspanel-pro-gen2/android/web`) are to read the same. So far they are
  copied by hand and can drift apart. Both should take them from one shared file, perhaps later in several
  languages, like the panel's own texts in `components/app_display/texts.json`.

- **Swiping between pages smoother, the first generation above all.** Done so far, measured per swipe frame
  (median, `dumpsys gfxinfo net.bruestel.ohpanel framestats`): OHpanel compiles itself fully ("speed", SelfCompile; as
  installed half of it ran interpreted): Gen2 17 -> 13 ms, Gen1 27 -> 18 ms, composing Gen1 7.6 -> 2.5 ms. The weather
  icon at 15 frames a second instead of 60, still while the row moves. The screen filled once, not four times (window
  background, two black boxes, the picture). The items' states each a state of its own (a state map recomposed all
  three pages kept composed at any item's change), the clock to the minute, touches and the page shown not read in
  composition: the row is no longer composed anew during a swipe. The page settles faster (StiffnessMedium).
  Measured each swipe on its own (8 swipes, the settling after the finger is off): missed frames Gen2 10-13 % -> 7-8 %,
  Gen1 13-20 % -> 8-16 %; the runs scatter by +-20 %, `input swipe` sends its moves unevenly (the drag's frames are no
  measure). Tried and worse: each page an offscreen layer (compositingStrategy Offscreen; the launcher's "page as a
  picture" the same in effect): drawing Gen2 4.5 -> 19 ms, Gen1 6.5 -> 9 ms. Earlier: the pager's neighbours not kept
  composed. What costs (Gen1, switched off for a measurement): the texts, a frame 19.3 -> 15.8 ms without them; the
  background nothing any more. Next to try:
  1. Texts cheaper: fewer text nodes (a block's texts in one Canvas, measured once), the clock's large digits.
  Tried without effect: the wake word's models paused while the row moves (they take about a tenth of a core; at
  rest the render thread a fifth, the main thread a seventh: the weather icon's frames).

- **Portrait on the 120.** The NSPanel Pro 120 stands landscape so far: every page is the landscape design fitted
  to the screen (Geo), so turned upright it would be a band in the middle. To try: the 120 upright, with the pages laid
  out for portrait as the ESP32's US portrait design has them (home, buttons, entities, weather, favourites, cover),
  and the editor's preview with it.
