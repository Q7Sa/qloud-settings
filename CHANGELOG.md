# Changelog

Mod versions only (`mod/gradle.properties` → `mod_version`). Every build handed to anyone gets a new version here first. `-dev` = pre-release test build.

## 0.4.0-dev (2026-12-12)

- **New: instant sync.** With Auto sync on, a change syncs about half a second after you stop moving the slider or click a toggle. You don't need to leave the Options screen or press Done. Other open instances apply it live, and their Options screen updates in place.
- **Changed:** the automatic upload delay is down from 2 s to 0.25 s.

## 0.3.2-dev (2026-12-12)

- **Fixed:** Push sent your *old* settings. Minecraft only writes options.txt when you leave the Options screen, so a FOV change followed by Push on the same screen looked like "already up to date". Push and Pull now save your current settings first.
- **Fixed:** after a Pull, the open Options screen still showed the old values, and closing it could undo the pull. The screen now refreshes so sliders show the pulled values right away.
- **Fixed:** an incoming automatic sync could throw away slider changes you hadn't left the screen with yet. They are now saved and merged first.
- **Fixed:** closing an Options screen without changing anything no longer counts as an edit, which could make your old values win a merge.

## 0.3.1-dev (2026-12-12)

- **Fixed:** the recovery key couldn't be copied. Click the key (or focus it and press Enter) to copy it. The box highlights on hover and shows "Copied to clipboard" with a check mark for a few seconds.

## 0.3.0-dev (2026-12-12)

- **New:** **Auto sync** checkbox in Qloud → Sync, on by default.
  - On: settings you change upload by themselves, and settings from your other PCs apply by themselves.
  - Off: nothing syncs on its own; use **Push** / **Pull**. You get a toast when the cloud has something new.
  - Turning it back on catches up right away.
- **Changed:** incoming settings always apply automatically, with the same safe merge and an undo backup. The "Apply: Auto / Ask First" toggle is gone.
- **Changed:** the Qloud → Sync tab now has the same **Push** and **Pull** buttons as the Options screen, replacing the old "Sync Now".

## 0.2.0-dev (2026-12-12)

- **Changed:** the single "Sync now" button is replaced by two clearer buttons next to "Qloud Settings..." on the Options screen:
  - **↑ Push** uploads this PC's settings to the cloud now.
  - **↓ Pull** gets the newest settings from the cloud now. Changes you haven't uploaded yet are kept and uploaded afterwards.
  
  Each shows a tooltip and a toast saying what happened. On a fresh instance, Push gets your cloud settings first, so it never overwrites the cloud with default settings.

## 0.1.1-dev (2026-12-12)

- **Fixed:** the game never finished loading on a player's first launch with the mod on MC 26.2+. The welcome screen opened while Minecraft was still starting.
- **New:** one-click **Sync now** button next to "Qloud Settings..." on the Options screen.
- **Fixed:** your own upload could come back as a "remote" update and undo your changes (e.g. music turned itself back on).
- **Fixed:** an incoming sync no longer overwrites settings you changed locally (real 3-way merge; the newer change wins).
- **Changed:** GUI scale is per PC by default. A newly linked instance no longer uploads its fresh defaults over your cloud settings.
- **Fixed:** the Options-screen button no longer duplicates on resize and no longer overlaps other buttons.
- **Changed:** all Qloud screens use one modern style with hover/pressed/focus states, 8 px spacing, and layouts that fit GUI scale 4.
- **Changed:** keybinds removed; Qloud opens from the Options screen. New Layered Counter logo.

## 0.1.0-dev (2026-12-07)

- First test build (Prism Qloud Test A/B).
