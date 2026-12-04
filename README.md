# გზა (Gza) — Georgian navigation for Android Auto

A turn-by-turn navigation app for Android Auto with a Georgian interface and Georgian voice guidance.
It is built on the Android for Cars App Library (1.7.0) and free OpenStreetMap services:
OSRM for routing and Nominatim for address search.

None of the usual routing engines produce Georgian instructions, so the app writes them itself
(`core/GeorgianInstructions.kt`). It uses proper grammar, not word-for-word templates.

| Situation | Spoken prompt |
|---|---|
| Turn ahead | ორას მეტრში მოუხვიეთ მარჯვნივ რუსთაველის გამზირზე |
| Highway exit | ერთ კილომეტრში გამოიყენეთ გასასვლელი მარჯვნივ, თბილისის მიმართულებით |
| Roundabout | წრიულ მოძრაობაზე გამოიყენეთ მეორე გასასვლელი და გადით წერეთლის გამზირზე |
| Named rotary | ჰეროების მოედანზე გამოიყენეთ მესამე გასასვლელი … |
| Two quick turns | მოუხვიეთ მარჯვნივ, შემდეგ მოუხვიეთ მარცხნივ ბარნოვის ქუჩაზე |
| Long stretch | გააგრძელეთ მოძრაობა თვრამეტი კილომეტრის განმავლობაში |
| Start / arrival | იმოძრავეთ ჩრდილოეთით … გზა მშვიდობისა! / თქვენ მიაღწიეთ დანიშნულების ადგილს, ის მარცხნივ არის |

Distances are spoken in words using the base-20 counting system (ორმოცდაათი, ოთხმოცი). Numbers
take the shortened form before -ში ("ორას მეტრში") and the full form in the genitive
("ხუთი კილომეტრის"). Street names take the correct ending ("…გამზირი → …გამზირზე", "ს1 → ს1-ზე").
Speech engines usually get this wrong when they read digits.

## Features

**Car screen**
- Map with OpenStreetMap tiles, a dark map at night, and the required © OpenStreetMap credit. While navigating the map turns with your heading; you can pan and zoom by touch or with the knob.
- Search with Georgian results first, limited to Georgia and ranked by distance from you. You can also type coordinates such as `41.7151, 44.7930`.
- Recent destinations appear before you type, so you can pick one while driving, when the car locks the keyboard.
- Route preview with alternative routes, each showing time and distance.
- Turn-by-turn guidance with maneuver icons, distance to the turn, the following turn when it is close, and the arrival time.
- Recalculates the route after a wrong turn (მარშრუტის გადაანგარიშება).
- Detects arrival, including which side of the road the destination is on.
- Keeps guiding when another app is on the car screen or the phone is locked. It uses a location foreground service and shows heads-up turn alerts in the car.
- Answers "Hey Google, navigate to …" (`geo:` intents).
- Test helpers: Android Auto's auto-drive mode, plus a **სიმულაცია** (simulate) button in debug builds.

**Phone screen**: grant permissions, check which Georgian voice is installed and test it, and get RHVoice if no voice is found.

**Voice**: uses whichever installed text-to-speech engine supports Georgian (`ka-GE`): your default engine if it can, otherwise for example **RHVoice**, which is free and has a Georgian voice. Prompts lower the volume of music instead of stopping it.

## Project layout

```
app/src/main/java/ge/gza/nav/
├── core/                  Pure Kotlin, no Android, unit-tested
│   ├── GeorgianNumbers.kt     numerals, ordinals, spoken & displayed distances
│   ├── GeorgianInstructions.kt  case endings + every maneuver phrase
│   ├── NavigationEngine.kt    snapping, progress, off-route, when to speak what
│   ├── Route.kt / Parsers.kt  route model, OSRM + Nominatim parsing
│   ├── Geo.kt / Polyline.kt / GeoUri.kt
├── car/                   Android Auto: service, session, screens, template helpers
├── map/                   MapRenderer (draws on the car surface), TileCache
├── nav/                   NavigationController (trip logic), NavigationService (foreground)
├── voice/GeorgianVoice.kt TTS engine selection + audio focus
├── location/              GPS + route simulator
├── data/Network.kt        OkHttp, routing, geocoding, recent places
└── phone/MainActivity.kt
app/src/test/              24 JVM unit tests for core/
```

## Build and run

1. Open the folder in a recent Android Studio. It uses Gradle 8.13, AGP 8.11.1, Kotlin 2.2.0, compile/target SDK 36 and min SDK 26. Studio may offer to upgrade these; that's fine.
2. In `gradle.properties`, set `gza.contactEmail` to your email. OpenStreetMap services require an identifying User-Agent.
3. Run the `app` configuration on your phone. In the app, grant location and notifications, then tap **ხმის შემოწმება** to test the voice. If no Georgian voice is found, install RHVoice and its Georgian voice.
4. In Android Auto, turn on developer mode: Settings → tap *Version* 10 times. Then in the ⋮ menu → *Developer settings*, enable **Unknown sources** so your debug build shows up in the car.
5. **Test without a car** using the Desktop Head Unit:
   - SDK Manager → SDK Tools → *Android Auto Desktop Head Unit Emulator*
   - Android Auto ⋮ → **Start head unit server**
   - `adb forward tcp:5277 tcp:5277`
   - run `desktop-head-unit` from `$ANDROID_SDK/extras/google/auto/`
   - Routes start from the phone's GPS position. On an emulator, first set the location to Georgia (Extended controls → Location, e.g. `41.6934, 44.8015`), or routing will fail.
6. **Simulated drive**: in a debug build, tap **სიმულაცია** on the route preview. Or run the command below, then start any route:
   ```
   adb shell dumpsys activity service ge.gza.nav/.car.GzaCarAppService AUTO_DRIVE
   ```
7. Run the unit tests with `./gradlew test`.

**No computer?** Every push to `main` runs `.github/workflows/build-apk.yml` on GitHub. It runs the tests, builds the debug APK, and publishes it on the repository's *Releases* page as `gza-debug.apk` under the `latest` tag.

## Before you publish

**Change the servers.** The defaults are free public servers that are only meant for development and testing:
- The OpenStreetMap tile policy forbids heavy use, such as distributing a heavy-usage app, without prior permission.
- The OSRM server is a demo service whose policy forbids heavy usage.

Set your own servers in `gradle.properties` (`gza.tileUrl`, `gza.osrmUrl`, `gza.nominatimUrl`). Self-hosting routing for Georgia is cheap:

```bash
wget https://download.geofabrik.de/asia/georgia-latest.osm.pbf
docker run -t -v "$PWD:/data" ghcr.io/project-osrm/osrm-backend osrm-extract -p /opt/car.lua /data/georgia-latest.osm.pbf
docker run -t -v "$PWD:/data" ghcr.io/project-osrm/osrm-backend osrm-partition /data/georgia-latest.osrm
docker run -t -v "$PWD:/data" ghcr.io/project-osrm/osrm-backend osrm-customize /data/georgia-latest.osrm
docker run -t -p 5000:5000 -v "$PWD:/data" ghcr.io/project-osrm/osrm-backend osrm-routed --algorithm mld /data/georgia-latest.osrm
```

For map tiles, use a commercial provider (MapTiler, Stadia, Thunderforest…) or your own tile server. For search, use your own Nominatim instance or a commercial geocoder.

**Other release steps**
- Google Play reviews Android Auto apps separately; see the *Car app quality guidelines* for navigation apps.
- The release build already only accepts Google's Android Auto hosts (`HostValidator` allow-list). Debug builds accept any host.
- Sign the release build with your own key.

## Known limitations and next steps

- Map tiles are pictures, so street labels turn with the map in heading-up mode. A vector map (for example MapLibre) would look sharper.
- Not included yet: lane guidance, speed limits, speed cameras, live traffic (OSRM times assume no traffic), offline maps, and the instrument-cluster display.
- All Georgian wording is in `GeorgianInstructions.kt` and its tests. A native speaker can adjust any phrase in one place.
- The `core/` logic is covered by the unit tests. The Android Auto layer was checked against the Car App Library sources but has not been compiled here. If the first Gradle sync in Android Studio reports a small API mismatch, fix it there.

Map data © OpenStreetMap contributors (ODbL).
