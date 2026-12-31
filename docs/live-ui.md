# AyushServer live UI • 2.0.1-dev1

Edit [studio-ui.json](../app-ui/studio-ui.json) on main. Use **Sync** in the app header or **Settings → Sync now**. Keep schemaVersion at 2 and minVersionCode at 48 for this engine. Future compatible UI revisions can change uiVersion independently of the installed APK.

## Change just the Start button

Find `live.views.btnSimpleStart`. For example, change background to `#B42336`, foreground to `#FFFFFF` and pressed to `#86182A`. Leave the ID unchanged so Android continues to manage the server and request permissions. Sync and check Home with the server stopped. Change the label or corner radius the same way.

## Design controls

- Use Android resource IDs from [Home](../android/app/src/main/res/layout/view_shttps_home.xml) and [Main](../android/app/src/main/res/layout/activity_main.xml) as keys under live.views. Additional roots are mainScreen, AppSettingsScreen, UpdateManagerScreen, LogsScreen, WebViewScreen, ToolsScreen, AboutDialog and QrDialog.
- Common options include visible, margin, marginTop, padding, elevation, opacity, width, height (minimum), weight and order among LinearLayout siblings. Measurements are in dp. Use statusCard, storageCard and configCard for Home section order. Use serverActions, openActions, shareActions and storageActions for button groups.
- Use text, hint, size (sp), bold, align (start, center, end), foreground and font on text elements. Avoid overwriting status fields, logs or input values. State-driven content may replace a custom label.
- Use background, radius, stroke and strokeWidth for buttons and cards. Button colors can include pressed and disabled. Set icon to play, stop, refresh, share, folder, settings, help, search, info, save or close. Set iconSide to end for a trailing icon. onColor and offColor work together on Material switches. Colors use #RRGGBB or #AARRGGBB.
- Native styles apply in this order: live.defaults by kind (text, button, switch, card), live.light or live.dark by kind, live.views by ID, then the active palette's views by ID. Use statusColor and navigationColor for Android system bars. Use transitionMs for tab transitions.
- Use live.translations with language keys and label IDs, for example `{"hi":{"btnSimpleStart":"सर्वर शुरू करें"}}`. Android uses the device language. Keep an English fallback.
- Add PNG, JPG, WebP, TTF or OTF files under app-ui/assets/ on GitHub. Use plain filenames with letters, digits, underscores and hyphens. Assets loaded from synced storage must be under 2 MB each. Images must fit within 2048 by 2048. Synced fonts can be used by font. Set src on an image element.

## Pages, controls and actions

Home, Logs and Settings use home, logs and dashboard. Keep Home enabled. Up to five bottom tabs can be enabled. For a new tab, add its ID, title, icon and enabled flag to navigation and supply a matching entry under live.pages. See monitor in the shipped configuration. Use page:details to show a page in a dialog without adding it to navigation.

The following object can be inserted under live.pages as a new page. Add a button with action page:shortcuts to open it.

```json
{
  "shortcuts": {
    "title": "Shortcuts",
    "children": [
      {"type":"text","text":"Server {status} on port {port}","bold":true},
      {"type":"row","children":[
        {"type":"button","text":"Copy URL","action":"native:btnSimpleCopyUrl"},
        {"type":"button","text":"QR code","action":"native:btnSimpleQrUrl"}
      ]},
      {"type":"button","text":"Restart","action":"server:restart","confirm":"Restart the server?","visibleWhen":{"serverStatus":"RUNNING"}}
    ]
  }
}
```

Use live.home.children and live.settings.children for extra content below built-in sections. Containers accept children. Available types are column, row, card, grid, expand, text, metric, button, divider, image, table, progress, chart, switch, check, select, radio, slider, input and search. Use columns for grid and rows for table. Use options for select and radio. Fields with IDs save local display preferences. Do not enter secrets in these fields. They do not grant permissions or modify server preferences. Search filters nearby text labels.

Status placeholders are {status}, {port}, {folder}, {auth}, {network}, {version}, {logs}, {memory}, {storage} and {battery}. Memory and internal storage show device usage percentages. Progress and chart read source values memory, storage or battery. Chart samples are temporary. Use visibleWhen with serverStatus, lan or field and equals. Server states are STOPPED, STARTING, RUNNING and ERROR.

Dynamic buttons accept action, actions (up to eight immediate commands), longAction, haptic and confirm. Supported commands include server:start, server:stop, server:restart, open_tab:monitor, page:details, ui:history, sync_github, dashboard:refresh, open_about, open_screen:app_settings, open_screen:update_manager, open_screen:native_tools, logs:copy, logs:clear, message:Hello, share:url, open_webview:/ and copy_text:Hello. Native shortcuts include native:btnSimplePickSaf, native:btnSimpleQrUrl, native:btnSimpleRefreshIps, native:btnSimpleCopyUrl, native:btnOpenSimpleWebUi, native:btnOpenSimpleBrowser and native:btnSimpleSaveConfig. Native buttons retain their original click handlers. Use a separate dynamic button for alternate actions.

## Separate files and recovery

An optional top-level modules map replaces individual live sections with JSON objects. For example, move the complete live.views object to app-ui/components/buttons.json and set `"modules":{"views":"components/buttons.json"}` in the root configuration in the same commit. Supported sections are views, home, settings, light, dark, pages, translations and defaults. Each file lives one directory below app-ui. Keep the resolved UI under 384 KiB and avoid deeply nested content.

Long-press the app title or use **Settings → UI history and recovery** to preview changed filenames, restore an earlier UI, use the bundled UI, return to the synced UI or toggle automatic checks and application of studio-ui.json-only updates. Automatic application is off by default. A manual sync selects the latest available configuration. File digests are checked against the GitHub tree for the selected commit. Invalid configurations are rejected before applying a sync.

The history retains four previous native UI configurations, including resolved JSON modules. It does not restore web files, image files, fonts, tools, user data or APK versions. Changes to Kotlin, Java, Android permissions, new action handlers or new types still require an APK update.
