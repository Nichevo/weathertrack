# What's new

Each release adds a section at the top. The app shows the one matching the installed version.

## 1.22 · Humidity in the graphs and details
- Today on the phone: the Next 24 hours graph has a humidity line in its own strip underneath, lined up with the same hours. Tap or drag on either to read an hour. Hour by hour shows each hour's humidity, and Next days gives each day's lowest to highest humidity and its dew point.
- History on the phone: Humidity is now a Measure, with the same charts, years, usual range and decades as the others. It is stored from 1991, so older years have none. Raw days (CSV) has it too.
- Today on the web page and the Windows app: humidity and dew point under the temperature, a humidity graph under Rain chance in Next 48 hours, and a humidity row in Hour by hour. Next days has humidity and dew point once the phone has this version.
- Places on the web page and the Windows app: each place's humidity now.
- History on the web page and the Windows app: daily humidity against normal, and humidity in Month by month.
- For today, the lowest to highest covers what is left of the day.

## 1.21 · The PC works out how sure each hour is
- In the Windows app, How sure in Hour by hour is now worked out on the PC. It asks every forecast source itself, so the scores no longer wait for the phone's last sync or need a newer version on the phone.
- It works for every saved place, not only the selected one and places with All sources on. It asks for a place when you open it, and keeps the scores current while the page stays open.
- Where the phone keeps a record of how well each source does, the better ones still count for more. Elsewhere they all count the same. The card says which, and when the sources were fetched.
- If the PC can't reach the sources, the phone's scores show instead, and the card says so.
- Blend of sources next to it uses the same numbers. Recording doesn't need to be on. The web page in a browser still shows the phone's scores, and the phone hasn't changed.

## 1.20 · The day as one bar, and hour by hour, on the PC
- The web page and the Windows app show the next 24 hours as one bar on Today: the colour of the sky through daylight, dusk and night, stripes where rain is possible or likely, and the weather and temperature above it. Sunrise and sunset are marked with their times.
- The same bar is on each place on the Places page. Every bar starts now and uses that place's own clock.
- Point at a bar for that hour's temperature, feels like, rain and wind.
- New Hour by hour under the graph, which stays as it was: 48 hours with weather, temperature, rain chance and wind. Choose an hour for its details.
- How sure each value is, hour by hour: temperature, rain, wind and cloud each get 1 to 4 for how closely the forecast sources agree, with the lowest and highest any source says. Sources with a better record here count for more. Feels like and humidity come from one source, so they have no score.
- How sure shows for the place selected on the phone and places with All sources on. It needs this version on the phone too, which now sends it with Sync to web. The phone's own screens haven't changed.

## 1.19 · Restore from a backup, warnings, and explainers on the PC
- Restore from a backup, in Settings › Backup to Dropbox. Pick a weekly backup or the daily copy that Sync to web sends. It is downloaded and checked first, then the app closes and opens again with the backup in place. If the backup won't open, what you had comes back by itself. What was on the phone is also kept for 7 days, with Undo the restore next to the button. Your settings aren't part of a backup, so they stay as they are.
- A warning when something has quietly stopped: a card at the top of Today, and one notification, when there has been no backup for 10 days, when Sync to web hasn't worked for 3 days, or when your PC hasn't recorded for 3 days. It goes away when the thing works again, or tap Hide.
- The web page and the Windows app now have the explainers and the comfort map. Under Right now, choose a value such as feels like, dew point, wind or UV to see what it means, where it sits on its scale, what it means for you and how today compares with other years. The comfort map shows the last and next 24 hours, your zone, your taps and where it gets too hot for the pup. The words and numbers come from the phone, so they match the app.
- When your PC is asleep or off, the phone now takes its places back after about 3 hours instead of a day, and hands them back when the PC records again. So a PC that sleeps overnight no longer leaves a gap in your other places' hourly record.
- Removing a place and Reset to defaults now ask first.
- The web page and the Windows app keep themselves up to date while they stay open. They look for newer data from the phone every 5 minutes, and when you come back to the window. Before, a page left open kept showing what it loaded, and "Phone: 5 min ago" stood still. Today stays where you had scrolled to when it redraws.
- UV explainer: late in the day it joined the last of today's sun and tomorrow's into one stretch, such as "from 4:00 PM to 4:00 PM". It now gives the next stretch, and says when that is tomorrow.
- Dew point explainer: around dawn, "Tonight" described the night just ending. It now describes the coming night, and "This morning" only the rest of this one.
- "At this place" comparisons no longer count last week as history in early January.
- Recording on a PC: turning it on at a second PC while the first was in the middle of its hourly round could let the first take the record back, and the second then turned itself off. The second now stays in charge.

## 1.18 · Your PC can record your other places
- New in the Windows app, under Settings: Record your other places on this PC. Every hour it saves the forecast for each place except the one selected on your phone, and every source for places with All sources on. It starts with Windows and keeps running by the clock when you close the window.
- While it does, the phone fetches those places every 6 hours instead of every hour, and leaves their other sources to the PC. Your selected place, widgets and alerts work as before. This starts within about 6 hours of turning it on.
- When you open one of those places, the phone fetches the PC's record of it from Dropbox and adds what it doesn't have. Places with All sources on are also brought in every 6 hours on Wi-Fi, so their scores keep going.
- If the PC is off or asleep, only its hourly detail is missed. After a day without it, the phone goes back to fetching everything itself.
- The PC and web pages read the PC's record as well as the phone's, on the Data page too.
- Settings › Background refresh shows what the PC is recording and when it last did.
- Needs Sync to web on, which tells the PC your places.

## 1.17 · Dropbox backup fix
- Dropbox backups no longer fail with "restore-check.db doesn't exist". Two backups running at once, such as the weekly one and a tap on Back up now, shared one temporary file and removed it from under each other. They now take turns, each with its own file. Tap Back up now once after updating.
- A backup carries on if you leave Settings while it runs, as long as Android keeps the app open.
- If a copy really is damaged, the message now says what is wrong with it.

## 1.16 · New look, explainers and a comfort map
- Today opens with the sky as it is now, using the same pictures as the 4x2 widget, with the temperature, the day's low and high, and when rain is likely. A slim bar with the place and temperature stays at the top as you scroll; tap it to go back up.
- Every section of Today now folds down to one line with its key fact, such as "Evening walk, today: good, best from 5:00 PM". Tap to open, tap its title to fold. The app remembers which ones you leave open. Next 24 hours, What to take and How is it right now? start open.
- Tap a value with a dotted line (feels like, wind, dew point, humidity, UV, pressure), or the rain line, for an explainer: what it means, where it sits on its scale, and what it means for your next walk, the pup, your skin type or your umbrella.
- Feels like, dew point and humidity also show how today compares with the same time of year in your stored history.
- See the full scale lists every step for eight measures, with now marked.
- New Comfort map: temperature across, dew point up, with the last and next 24 hours as a trail. Your Chilly and Too warm taps are drawn on it and set your comfort zone once there are 3 of either from the last year; until then it's a standard zone. The red area is too hot for the pup, using the limit in Settings.
- Air pressure is now downloaded with each forecast and kept in the stored raw downloads.
- White cards on a pale blue page, or navy in dark mode, across the whole app.

## 1.15 · Windows app that updates itself
- The web page can now be installed as a Windows app, with its own window and Start menu entry. Sign in to Dropbox once with a code; no web address or redirect setup is needed.
- Its Settings page shows which version runs and what is new. Update and restart fetches the new version, checks it is the published file, installs it and opens the app again, still signed in. Nothing is installed without a click.
- The phone app itself hasn't changed.

## 1.14 · Bug check and staying signed in
- Weekly Dropbox backups work again. Since 1.7 each one failed its own check after a database update, so no new weekly backup was kept. Tap Back up now once after updating.
- The phone stays connected to Dropbox unless Dropbox itself ends the sign-in. If that happens you get one notification, and Settings says so with a button to connect again. The box for the Dropbox code now survives switching apps to copy it.
- The web page keeps its sign-in when Dropbox or the network is having trouble, instead of asking you to sign in again. Signing out there now also cancels that sign-in at Dropbox, and other tabs follow. If the normal sign-in won't work, you can use a code instead.
- On an iPad, add the web page to the Home Screen and sign in from that icon: Safari can forget the sign-in in a normal tab after about a week without a visit.
- Sync to web no longer misses days after the phone has been offline a while, and monthly files keep growing through the month. The next sync fills any gaps still on the phone.
- Rain times are right: hourly rain was shown up to an hour late and 15-minute rain 15 minutes late, because Open-Meteo gives rain for the time just before each stamp.
- Today, the map and Sources refresh when you come back to the app after a while, and the map stops animating in the background.
- The morning alert is no longer pushed back when the app restarts.
- When My location moves more than 20 km, the old place is kept with its history and a new one is made.
- Reset settings keeps your Dropbox connection, Sync to web and learned comfort points.
- Smaller fixes: switching place quickly no longer shows the last place's data, map tiles wait before retrying when offline, an empty power file no longer crashes the import, and a database copy taken during a refresh is complete.

## 1.13 · Sync to web, for a PC or iPad page
- New Settings › Sync to web (needs Dropbox connected). It puts your data in the Dropbox app folder, under web, for the WeatherTrack web page on a PC or iPad: a summary of Today for every saved place after each refresh on Wi-Fi, and once a day every table split by day or month, three small Forecast check summaries, a list of the files, and a copy of the whole database.
- Only files that changed are sent. A file already in Dropbox is never replaced by a smaller one, so forecasts the phone later thins out stay in full in Dropbox. A long first sync carries on in the next run.
- Sync now sends everything straight away and shows how much is in Dropbox.

## 1.12 · Day chart, UV through the day and wider walk times
- New Next 24 hours chart near the top of Today: temperature and feels-like lines over rain-chance bars (dark from 40%, with mm on the wet hours), walk times shaded and a line for now. Tap or drag to read any hour. Underneath: when rain is likely and how much, and the warmest time.
- Outside today has a UV curve for the day: coloured by band (low, moderate, high, very high, extreme), a dashed line at UV 3 where sun protection starts, your walk times shaded, and a line for now.
- Walk times now default to 6 to 10 am and 4 to 9 pm, and saved walk times move to these once on update. You can still change them in Settings.

## 1.11 · What to take, garden and blend check
- The jacket card is now What to take: one headline for the most important thing, then six tiles for rain jacket, umbrella, windbreaker, warm jacket, hat and sunblock. Tap a tile to see why.
- Umbrella or rain jacket: rain in light wind says either will do; once gusts reach 35 km/h (changeable in Settings) the umbrella tile turns red, "too windy", and the headline says "Rain jacket, not umbrella".
- Windbreaker is for wind that makes it feel cool (it stays off for a warm breeze, or when a rain or warm jacket already keeps the wind out). Warm jacket follows the feels-like setting.
- Hat and sunblock follow the UV index in daylight hours, with the times UV is 3 or more. Fair skin types get a "maybe" on sunblock from UV 2. Below about 4° the hat tile asks for a warm hat instead.
- Each walk card has a Take: line for that walk's own hours, for example "Take: 🧥 rain jacket · 🧢 sun hat until 6:00 PM".
- The lock-screen line, the 4x2 widget badge and the morning notification now use the same what-to-take call instead of "jacket yes/no". Forecast check's jacket score is now the "rain/wind/cold call" (whether any cover-up was needed), scored as before.
- New Garden card: soil water left after the last weeks of rain and drying (FAO evapotranspiration from Open-Meteo, 30 days back and 7 ahead), days since useful rain, the next useful rain and whether it's enough, and when to water. Your Rain and Heavy reports count on days the model kept dry. Set how sheltered the garden is in Settings, Outside. The old one-line garden hint and the washing-drying line now live in this card.
- Sources opens on a new Overall page: a tile each for rain, temperature, wind and cloud saying whether our blend is going well, mixed or struggling, against the best single source and the plain Open-Meteo forecast, over the last 14 days, with the 3-day trend.
- The blend is now scored as a source of its own ("Our blend"), rebuilt day by day with only the weights it had at the time. It shows in the Sources past hours, days and weeks, and its daily record is kept with the others. This is the first step to making the blend the main forecast.

## 1.10 · Weather scenes on the widget
- The 4x2 widget's background now shows the weather: clear sky with sun glow, hot day (28° or more), partly cloudy, overcast, sunrise or sunset glow, clear night with moon and stars, cloudy night, rain by day and by night, fog, snow and thunderstorm.
- Night and the sunrise/sunset glow follow today's sun times, so they switch on time even between forecast downloads. The glow shows within 45 minutes of sunrise or sunset when it's clear or partly cloudy.
- The scenes are built into the app, so nothing extra is downloaded. Each has a soft shadow behind the text so it stays easy to read.

## 1.9 · Widget clock
- The 4x2 widget's time under the place name is now a live clock, like the second clock below it. Before, it was the time the forecast was downloaded, with no label, so it looked like a clock that had stopped.
- The download time is still there, marked "upd" (for example "UV 2 · upd 5:35 · 7:03 PM"), so you can see how fresh the forecast is.
- When the widget redraws and finds a forecast more than 45 minutes old, it now asks for a fresh one for your place straight away instead of waiting for the next hourly pull, which the phone can hold back when it's idle or the battery is low.

## 1.8 · Time zones map
- New Time zones layer on the map, under World in the layer menu. Each zone is coloured by its offset from UTC, with its local time, city and offset written on it.
- Your place's zone is outlined in blue. Tap anywhere to see that zone's clock: the time there, its offset, how far ahead or behind you it is, and when daylight saving next starts or ends.
- The timeline steps through the next 24 hours, so you can see what time it will be elsewhere when it's, say, 7 pm here. Clocks tick over each minute while the map is open.
- Works offline: the zone borders are built into the app (from timezone-boundary-builder, © OpenStreetMap contributors), and the clocks use your phone's own time zone rules, so daylight saving changes stay right as the phone updates.
- The map zooms out further on this layer, to see most of the world at once.

## 1.7 · How hard it's raining
- The Raining / Dry buttons on Today are now four: Dry, Spitting, Rain and Heavy. Spitting means under 0.5 mm an hour, Rain 0.5 to 4, Heavy over 4.
- Tap either widget (the 4x2, or the map on the rain map widget) for a pop-up with the same four buttons, so you can report without opening the app. It also has a button through to the app.
- Forecast check: "Your reports" now says how often the forecast amount was in the same band as what you saw, how often it was too heavy or too light, and a table of what you reported against what the forecast said.
- Sources: each source's amount is checked against your level too ("amt" under Your reports). When you both call it wet, a source loses a little rain weight for each step its amount was off, so the blend favours sources that get the intensity right.
- The export's user_report table has a new rain_level column (dry, spitting, rain, heavy). Reports made before this release keep an empty level: dry ones still count as Dry, raining ones count for wet or dry only.

## 1.6 · Map layers
- The map's title is now a menu: tap "Rain map ▾" to switch to cloud, wind, temperature, UV, humidity or fog. Each item says where its data comes from and whether it's live or a forecast.
- Cloud splits into all, low, mid and high cloud. Wind shows speed or gusts with arrows. Temperature shows actual or feels like. Values are written on the map and the legend gives the figure at your spot.
- The weather layers step hour by hour through the next 24 hours, and Thunder risk can sit on top of any of them.
- Satellite: live Himawari infrared images from NASA, every 10 minutes for the last 2 hours, over the whole country.
- Pressure and storms: sea-level pressure lines every 4 hPa with highs and lows, wind colours, and any active tropical cyclone's track and forecast cone (from GDACS) for 3 days ahead. A card says how far away the nearest cyclone is.
- Weather fronts aren't drawn: they're only published as finished chart images under copyright, so the pressure lines and lows stand in for them.
- Fix: moving the map or switching layers no longer shows "Forecast: StandaloneCoroutine was cancelled". A download replaced by a newer one now stops quietly, here and on the other screens.

## 1.5 · History tabs and explorer
- History now has tabs across the top: Past weather, Forecast check, Home energy and Data. They replace the small icons, and tapping History in the bottom bar always brings you back to Past weather.
- Past weather opens with "this month so far": highs against normal, rain as a share of normal, and rain days.
- New explorer: pick High, Low, Rain, Sun or Gusts, a month, season or year, and compare with the last 2 years, the usual 1991–2020 range and decades. For highs, lows and rain the month-by-decade chart keeps its low-to-high bars with rain. Rain and sun build up through the period on the chart; highs, lows and gusts show day by day.
- The year-on-year table adds how far each year was from normal, a count of notable days (rain days, sunny days, frosty nights…) and its rank since records began ("4th driest").
- "Save this view" writes the table and chart lines to CSV; "Raw days" saves every stored day behind it.
- Forecast check: chips at the top jump straight to each section.
- Every saved place now builds its record in the background, not just the one you have open: Forecast check actuals and earlier runs, home climate and the archive history all sync for each place about twice a day.
- Places: a new "All sources" switch saves every forecast source hourly for that place too, so Sources can score them there. It's off by default because it costs about 13 downloads an hour per place.

## 1.4 · Clearer Sources page
- One Rain / Temp / Wind / Cloud switch at the top of Sources now drives every section.
- How far ahead is shown as clock times: each lead window says the hours it covers right now (e.g. "1–7 pm · 6–12 h ahead"), and a strip shows which window each upcoming hour's blend uses.
- New "Accuracy by how far ahead" heatmap: every source against every lead window, coloured poor to good, with thin evidence faded.
- "Detail by window": share of the blend as bars, the score, hours checked and your reports for the window you pick, plus every window's weights side by side.
- A chart of each source's accuracy from 1–2 days out to the last 3 hours; tap a source to highlight it.
- "When forecasts settle" is now on Sources too, as bars on a 2-days-to-now axis with a coloured table.
- All score tables, including Past forecasts, use one smooth red-to-green colour scale.

## 1.3 · Pollen and folded widget
- Our own hay fever estimate where there's no pollen forecast (all of NZ): a pollen season calendar times the weather. Warm, sunny, dry and breezy days raise it, rain clears it, and a sunny day after rain can bring a burst. Today shows Low, Moderate or High with the main reasons and the worst time of day. It's an estimate, not a measured count.
- New "No symptoms today" button next to Pollen. After 30 reported days (at least 5 of each) the estimate fits itself to you.
- Forecast check: how the pollen estimate did on the days you reported.
- Forecast check: "How the weather links up here" works out from your own actuals how cloud, low cloud, sunshine, wind and rain move the day's high and the overnight low, with the season taken out. Each link has a scatter chart.
- Forecast check: bar charts for jacket calls by how far ahead and for when each source's forecasts settle.
- The season calendar is a plain file in the app (pollen_calendar.csv), so it's easy to adjust.
- 4x2 widget on a folded phone: bigger day rows and the spare height shared out evenly, to match the unfolded look.

## 1.2 · Comfort and lead time
- The app learns from your Chilly and Too warm taps: once there are 3 of a kind from the last year, where you usually feel it replaces the jacket feels-like and too-hot settings, and walks flag "Warm for you". Settings shows what it has learned and can switch it off.
- Sources are now scored separately by how far ahead the forecast was made (up to 3 h, 3 to 6 h, 6 to 12 h, 12 to 24 h, 1 to 2 days), and the blend uses the weights for each hour's lead.
- Sources: Wind and Cloud next to Rain chance and Temperature in the side-by-side grid and in Past forecasts (hours, days and weeks), shaded by how far off they were.
- Forecast check: "When forecasts settle" shows how far ahead each source got rain, temperature, wind and cloud right and then stayed right.
- Forecast check: jacket calls scored 1, 3, 6 and 12 hours ahead.
- Today: big changes since the morning, like "Rain at 3 pm up from 20% to 60% since 6 am".
- Every forecast run is now kept for a week so these can be worked out. Older hours keep the latest forecast in each lead group.

## 1.1 · Harden
- Stored data stays a sensible size: downloads older than 30 days are compressed, failed downloads are removed, and older forecasts are thinned to one an hour (or every three hours, or kept in full, your choice on the Data screen). It runs weekly while charging and idle, or with "Tidy up now".
- Lighter on the battery: background refresh waits for a battery that isn't low, the rain map widget redraws every 30 minutes when the screen is off or battery saver is on, and rain-soon checks relax in battery saver.
- Every database upgrade is now tested from the very first version on each build.
- Dropbox: each backup is checked before upload, and "Test the newest backup restores" downloads and opens the latest one.
- Settings: "Report a problem" opens a GitHub issue with app, device and download details (no places, coordinates or accounts). The last crash is kept to include.
- NZ tides now use LINZ's official predictions for the nearest standard port, with a port picker in Settings.
- Lightning: live strike data isn't allowed for apps like this, so the thunder risk layer stays.

## 1.0 · Clouds, wind and roadmap
- Cloud layers on Today (low, mid and high), with what they mean: "Low cloud until 11 am keeps it near 16°", "Clear tonight: cold, frost possible".
- "Sunny" now looks at low and mid cloud only. Thin high cloud no longer turns a sunny day into "Overcast".
- Forecast check: wind speed, gusts, wind direction, cloud cover and low cloud, each by lead time with the range 8 in 10 hours landed in.
- Forecast check: a sunny-or-not score for daylight hours.
- Forecast check: daily high misses grouped by low cloud, clear and mixed days. On a low-cloud day Today's likely range for the high comes from past low-cloud days once there are 10 of them.
- Actual wind speed and direction are now downloaded, and the last 92 days of earlier forecasts are fetched again with wind and cloud.
- Sources: wind and cloud are scored for every source and blended on their own records, separately from rain and temperature.
- Settings: this What's new page, the Planned list, and a check for a newer build on GitHub.

## 0.1 · First builds
- Jacket yes/no call for the next hours, hot / cold / rain-soon triggers and walk windows.
- Rain radar map and the 4x4 rain map widget, the 4x2 detail widget, and lock screen weather.
- Every forecast stored as issued, Forecast check against what happened, and Raining/Dry reports.
- Several forecast sources side by side, scored here and blended, with rain and temperature weighted separately.
- History back to 1940, year-on-year months, the seasonal graph with the ECMWF outlook and El Niño / La Niña effects.
- Home heating and cooling insights, tides, UV and air quality, official warnings, wind direction.
- Chilly / Too warm / Pollen buttons, raw data export and Dropbox backup.
