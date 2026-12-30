# Mockingbird for Android

Mockingbird is a GPS simulator for Android 8 and newer. The map, place search, zone rules, road graph, saved trips and playback work without a connection.

## Getting started

1. Install the signed APK if you have a distribution build. Local release builds produce an unsigned APK and need a signing key. For a development install, build the debug variant. Choose **Mockingbird** under **Developer options → Select mock location app**.
2. Allow location access, including precise location for zone entry. Allow notifications for foreground controls. The joystick needs permission to display over other apps.
3. The map opens on your last device fix, or on the current simulated position if a run is active. Pan to browse. Use the **Current location** crosshair to return and resume following without changing the selected target.
4. Choose **Fixed**, **Route**, **Random**, **Zones** or **Joystick** from the single mode bar. Tap the map to place a pin. Open **World** to search offline by city or country, refine the location and choose **Use point**.
5. Expand the bottom panel to edit settings. Drag its header or use the chevron. On a wider display the settings dock beside the map. Start applies the plan. Stop releases the GPS provider.
6. **Tools** opens the saved library, offline maps, device tests and the local mode assistant. The assistant recommends modes from your words and never starts a simulation by itself.

The APK includes an offline world map, street networks for 130 areas, a route planner and place search. It requests neither internet permission nor network state access. No account, extra map pack, API key or online route service is needed. Optional file pickers can open local files.

## Fixed and Random

**Fixed** holds one point. Expand **GPS details** to set the reported horizontal accuracy, altitude and bearing. Accuracy is an uncertainty value. The selected pin stays in place.

**Random** supports a radius from 5 m to **Whole world** (20,015,087 m, rounded up to include the antipode). Tap the center, measure the radius with **Set edge**, or tap a numeric value and type an exact setting. **Choose area** accepts coordinates, a fresh device fix, a saved point or a saved area. **Save area** stores the center and movement settings together.

- **Walk** moves continuously between points. It accelerates and slows on approach at up to the chosen pace. It stays inside the circle and can cross buildings. Use Route for street-following movement.
- **Scatter** samples uniformly across the surface of the selected area. Select **Randomize every** and scroll the hours, minutes and seconds wheels. Choose any whole second from 1 second to 24 hours. At 24 hours the minute and second wheels lock to zero. Tap a value or use the keyboard arrows to adjust a wheel. **Apply** commits the interval and **Cancel** keeps the draft unchanged.
- Between samples the app refreshes the same GPS point. Pause freezes the countdown. After device sleep the next refresh skips missed samples without replaying them. Earlier fractional intervals round to the nearest whole second with a minimum of 1 second. The timer applies to Scatter in both Random and Zone Wander. Walk continues at the selected pace.
- While running, the panel shows the actual distance from the center. **Show whole area** frames the circle. The crosshair follows the current location again.

## Reading the status

The badge shows the active mode even when another panel is open. Tap it for coordinates, the source, age and a **Show on map** shortcut. The round dot and badge use the same color. Teardrop pins are editing targets.

| Color | Meaning |
| --- | --- |
| Blue | Last non-mock reading while simulation is off or waiting for zone entry |
| Yellow | Finding GPS, connecting or waiting for a matching reading |
| Red | Android reported a fresh non-mock reading during simulation |
| Purple | A recent mock GPS reading matches a point supplied by this run |

The check covers Android location providers available to this app. It cannot determine what other apps see. A fresh non-mock reading takes priority. Stopping restores the last real point held in memory and requests a refresh while the app is visible. Mockingbird does not save a history of device fixes. Mockingbird stores pins, routes, zone centers and settings in private app storage and excludes them from Android cloud backup. Android device transfer can carry the library to a new device. The local GPS provider flag and map caches are excluded from migration.

## Real entry zones

1. Select **Zones** and tap a location or choose **Create zone** or **New zone**.
2. Tap **Center** to move the entry circle. **Set edge** measures the radius from its center to your next tap. The entry radius starts at 10 m and can cover the whole world. Enter a name. **Use GPS** sets the circle center from a fresh, precise, non-mock reading. The map crosshair only moves the view.
3. Choose **Next · Automation**. The second map sets an independent simulated target in purple. **Hold** stays on one pin, **Wander** uses Walk or Scatter, and **Saved trip** plays a saved route. The zone keeps its own copy of a saved random area.
4. Save the zone. While Mockingbird’s location foreground service is running, the first fresh, precise device fix clearly inside an enabled area activates it. This works with the app in the background. A real fix whose accuracy band clears the outside edge ends the visit. Old, simulated or uncertain positions cannot trigger a handoff. Overlapping zones use the saved order. Choose **Move first** to change priority. Put a worldwide fallback last so more specific zones can take priority.
5. A zone takes over the current tool automatically. On exit, an interrupted tool resumes at the same position and keeps its pause state. If no tool was running, Mockingbird returns to watching. A draft by itself never starts a simulation.
6. To override, open **Fixed**, **Route**, **Random** or **Joystick**, prepare a plan and press **Start**. Confirm the switch to replace the interrupted tool and skip the current visit, including zones already overlapping that position. Stopping the manual tool does not immediately restart the same zone. Once a real exit is observed, a later visit can take control again. **Resume zones** clears the skip explicitly. A worldwide zone has no physical exit, so use **Resume zones** or disable and re-enable it.
7. **Stop action** ends the simulation and skips that visit. Disable individual zones with their switches. **Stop watching** in the foreground notification stops monitoring until you reopen Mockingbird or choose **Resume zones**. After a reboot or force stop, open the app to resume watching.

### Checking location while simulating

Android’s [test provider](https://developer.android.com/reference/android/location/LocationManager#addTestProvider(java.lang.String,%20android.location.provider.ProviderProperties)) replaces the device GPS provider. During simulation Mockingbird checks independent real readings already available from Android. It does not start a network location request. If Android provides no usable real fix, **Zones → Automatic GPS checks** lets you opt in to a brief release of simulated GPS, up to 6 seconds every 30 seconds. **Other apps may see your real location during a check.** Turn the switch off to keep the simulation uninterrupted. Without a fresh precise reading, entry or exit waits until one becomes available. Visits between checks can be missed.

The permission choice and skipped zone IDs stay on this device. Device location history is never stored. Route position and other interrupted playback state stay in memory only. A service restart can restore monitoring but does not start an old manual tool by itself.


## Routes and offline coverage

1. Open **Route**, choose **Walk**, **Run**, **Bike** or **Drive**, then choose **From**, **To** and optional **Via** pins. **World** searches countries, regions and towns offline. Try **Tennessee**, **Nashville, TN** or **Broadway, Nashville**. A street result is a point on the mapped street. House numbers are unavailable.
2. **Follow map** plans a real street path where detailed data is included. Press **Find route** to inspect the line before starting. For a ready-made example, choose **Included areas → Try a trip**, then select a city. This previews a trip without starting location simulation. The paired endpoints are tested in all four modes.
3. Walk and Run prefer paths and footways. Run penalizes stairs. Bike favors cycle infrastructure and rideable paths and excludes steps. Drive stays on vehicle roads and excludes the path, footway, bridleway, track, cycleway and stair classes. The router considers access restrictions, barriers, one-way streets, bicycle exceptions, roundabouts and tagged speeds. Some local regulations, turn restrictions, temporary closures and conditional access rules are outside this model. Use the app for simulation only.
4. A detailed route matches all pins to a connected network for the chosen mode within 120 m, and starts and ends on that network. The panel shows the maximum adjustment. Change modes to recalculate using the original pins. Adjusting the cruise limit keeps the chosen mode. **Edit pins** returns to the original taps.
5. For a custom path, choose **Draw lines**. This explicitly connects your pins directly. **Import GPX** accepts a single continuous track or route up to 5 MB and 20,000 points. Timed legs set speed caps. Repeated stationary points add waits. GPX playback follows the recorded shape in all four modes.
6. **Stop** and **Slow** add a pause or speed limit on the nearest leg. Red squares show stops. Yellow dots show slowdowns. Local speed limits, stop signs, signals, yield signs, speed bumps and corner angles affect playback. Signal slowdowns and stop duration are simulation choices. A non-repeating route returns to enabled zones at arrival. With no zones enabled it holds the arrival point until stopped. Select **Save preset** to keep the geometry and timing in the library or use it in a zone.
7. **Show full route** frames the trip. The crosshair restores following. Pausing freezes progress. For **Follow map**, **Repeat route** finds a return route on the same offline graph, respecting its direction and access data. Save a round trip to use repeating street playback in a zone. Older open street trips play once until you plan a return. A manual or recorded trip with repeat selected restarts at its beginning.

### What is in the APK

- **Tools → Offline maps and sources → Browse included areas** lists each street and trail area, its country and approximate width. Coverage can be incomplete near the edges, especially at state and national borders. Tennessee has detailed areas around Bristol, Chattanooga, Clarksville, Cookeville, Crossville, Franklin, Jackson, Johnson City, Kingsport, Knoxville, Memphis, Murfreesboro, Nashville, and Pigeon Forge and Gatlinburg.
- Outside these areas the world atlas still supports pin placement, search, Fixed, Random, Zones, Joystick, drawn paths and GPX. Tennessee's overview adds OpenStreetMap highways and regional roads at local zoom. Driving between cities can use the generalized major-road graph. Orange sections indicate estimated connections. Overview roads lack street-level direction and access detail and are never used to infer a footpath or bike trail.
- Optional local data can extend coverage. Import one standard uncompressed OpenStreetMap XML extract with nodes before ways, up to 16 MB and 100,000 nodes. It takes priority over bundled streets in its bounds. An MBTiles, compatible SQLite or ZIP archive containing Mapnik/{z}/{x}/{y}.png tiles can extend the background.
- The route example coordinates, source URLs, original extract checksums and packed checksums are in app/src/main/assets/streets/index.tsv. Each area is separately compressed. The renderer loads the area in view and draws street detail in the background.

## Device tests

Use **Tools → Device tests** without starting a GPS session.

- **Notification** posts a silent local sample under Mockingbird’s identity. Edit the title and message, post again to update the sample, or clear it. Android notification permission is required.
- **Contact** generates fictional details with a reserved sample number and example.com email. **Copy details** copies them to the clipboard. **Review in Contacts** opens the system contact editor. Nothing is saved to Contacts automatically.

### Try the included examples

The files under tools/examples are synthetic test fixtures. In Mode-park.osm, route from 51.00000, 0.00000 to 51.00000, 0.00400. Walk and Run use the footbridge, Bike takes the cycle trail and Drive follows Park Road. Import Mockingbird-sample.gpx under Route to try a timed five-second wait. Import Signal-loop.osm under Offline maps, then plan from 37.77490, -122.41940 to 37.77590, -122.41840 to try a signal, a turn and a stop sign. Reverse the pins to see the one-way loop.

## Data and credits

- [Natural Earth](https://www.naturalearthdata.com/about/terms-of-use/) public-domain 1:10m countries, regional boundaries, urban areas, lakes, rivers and [roads](https://www.naturalearthdata.com/downloads/10m-cultural-vectors/roads/) are projected into vector tiles and converted into a graph with estimated speeds and marked connectors.
- The offline index includes 258 countries and territories, 4,576 regions from Natural Earth, and 80,091 cities and towns adapted from the GeoNames cities5000 dataset and additional U.S. entries from cities1000. GeoNames data is available under [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/). [GeoNames downloads](https://www.geonames.org/export/).
- The street database in app/src/main/assets/streets is derived from data © [OpenStreetMap contributors](https://www.openstreetmap.org/copyright) supplied by [BBBike](https://download.bbbike.org/osm/bbbike/) and [Geofabrik](https://download.geofabrik.de/). The derived street database is available under [ODbL 1.0](https://opendatacommons.org/licenses/odbl/1-0/). It is included intact in the source bundle. The street pack writer and reader are tools/build_streets.py and StreetMap.readPacked. For optional local imports, follow the terms for that data.
- Assets ship in app/src/main/assets. No geography download is required to build. To regenerate the atlas, install numpy, shapely 2.1 or newer and pyshp 3 or newer under Python 3.11 and run `python tools/build_world.py path-to-scratch-folder`. Input files are cached there. Source hashes are recorded in tools/world-sources.txt.
- To refresh the city packs from local OSM PBF inputs, use Python 3.11 and osmium 4.4 with `python tools/build_streets.py PATH_TO_PBF PATH_TO_PACKS`. Run `python tools/index_streets.py PATH_TO_PACKS --examples tools/example-pins.tsv` to install the packs. CoverageTest checks the pins and writes per-mode reports to app/build/reports/coverage. These tools are for maintaining the data. They are independent of the app build.
- The Tennessee overview uses `tools/build_regional_roads.py` and the same [Geofabrik Tennessee extract](https://download.geofabrik.de/north-america/us/tennessee-261229.osm.pbf) as the Tennessee street packs. The road overlay is available under ODbL 1.0 in `app/src/main/assets/regional-roads.atlas`.

## Building and testing

Open this folder in Android Studio. Install Android SDK 37 and use JDK 21. Let Android Studio create local.properties or copy local.properties.example and set sdk.dir. The project uses AGP 9.3.0, Gradle 9.5.0 and the Android plugin's built-in Kotlin support. The offline Gradle command assumes the SDK, wrapper distribution and Maven dependencies are already cached on the development computer.

```powershell
.\gradlew.bat clean build lintDebug lintRelease testDebugUnitTest assembleDebugAndroidTest --offline --warning-mode all
```

To run the same JVM suite against the release variant, use the extra Gradle switch below. The default Android Gradle plugin configuration only creates the debug suite.

```powershell
.\gradlew.bat --offline --warning-mode all "-Pandroid.onlyEnableUnitTestForTheTestedBuildType=false" :app:testReleaseUnitTest
```

The debug APK is in app/build/outputs/apk/debug. The release build is unsigned and needs a private release key for distribution. The application ID is com.mockingbird.location.

Run instrumented tests on a dedicated emulator with precise location, mock location and notifications allowed and a current device GPS fix. They navigate modes, check the single recenter control, resolve streets, edit and cancel zone drafts, test local notifications, and compare Android provider readbacks to route geometry. Use a disposable emulator because testing saves settings.

The two GPS transition tests need the emulator's virtual GPS receiver. Install the app and matching Android test APK, grant overlay access, enable airplane mode, and run the following with the emulator serial from `adb devices`.

```powershell
python tools/verify_zone_gps.py --serial emulator-5554
```

Use `--case visit` for background entry, per-visit override and route restoration. Use `--case world` for every manual tool and explicit rearming of a worldwide rule.

If Android revokes mock access during a run, reselect Mockingbird in Developer options and reopen the app to finish releasing the GPS provider.

## Building outlines in 1.2.3

At street zoom the San Francisco map includes local vector building outlines from OpenStreetMap contributors under ODbL 1.0. Other areas retain the existing offline map. Satellite imagery is not included. Source extract https://download.bbbike.org/osm/bbbike/SanFrancisco/SanFrancisco.osm.pbf (SHA-256 a6ba5f921ff87542eaca87cc3b676e374aaf9c67bbbd88e82895a94c6d03db7e). Use tools/build_footprints.py with osmium to regenerate the bundled outlines.
