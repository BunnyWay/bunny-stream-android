<!-- markdownlint-disable MD024 -->
# Changelog

All notable changes to Bunny Stream Android are documented in this file. The format follows
[Keep a Changelog](https://keepachangelog.com/), and the project follows semantic versioning:

- `MAJOR` versions may include breaking API or behavior changes.
- `MINOR` versions add functionality in a backward-compatible way.
- `PATCH` versions include backward-compatible bug fixes and maintenance updates.

## [Unreleased]

### Added

- CMCD v2 event mode: with `BunnyStreamConfig(cmcd = CmcdConfig(eventMode = true))` the players
  send Common Media Client Data beacons to Bunny's collector: play state changes, a heartbeat
  every 30 s, bitrate changes and fatal errors with the player's error code and HTTP status, and,
  while a live stream has not started yet, a "waiting" event every 30 s. A playback's beacons and
  its media requests share one session id. The live player keeps one session for as long as it
  shows a stream, as the iOS SDK does: waiting, the live edge, the retries after a failure and the
  recording once the stream ended all report it. A VOD retry within a minute of a failure keeps
  the failed playback's session. Beacons are batched, retried when they fail and capped at 500 waiting records.
  Beacons name the library's pull zone, read from the `/play` endpoint, which the collector
  requires: a playback whose play data has no pull zone sends no beacons, and a live stream starts
  reporting "waiting" once its play data has arrived. Off by default;
  `eventEndpoint` and `eventBasicAuth` point it at another collector, such as a staging one.
- `CmcdConfig(requestMode = false)` turns off the `?CMCD=` query on media requests, which stays
  on by default. `BunnyPlayer.playVideo` takes the instance's `cmcd` settings; when you call it
  yourself and leave it out, the default instance's settings apply.
- `pullZoneId` on `VideoPlayData`, `LiveStreamPlayData` and `PlayerSettings`: the library's pull
  zone, as the `/play` endpoints return it.
- `BunnyStreamConfig.defaultUserAgent()` returns the SDK's User-Agent (OS version, device model,
  device type and SDK version) without an SDK instance.
- 24/7 live streams: `LiveStreamType.CHANNEL`, next to the default `LiveStreamType.EVENT`. Set it
  with `LiveStreamCreateRequest.streamType` and read it from `LiveStream.streamType`. A channel has
  no publishing time limit and no 12-hour limit on its schedule, but it can't record a VOD. A type
  the SDK doesn't know yet reads as `EVENT`.
- `LiveStreamCreateRequest.autoStartOnIngestDetected` and `LiveStream.autoStartOnIngestDetected`:
  the stream goes live as soon as the encoder sends video, without a `startLiveStream` call.
- `liveStreamRepository.updateLiveStream(libraryId, streamId, LiveStreamPatch)` changes only the
  fields you set and returns the updated stream. Setting a field to `null` removes it, so you can
  now clear a scheduled start or end time (also while the stream is live), a description, a
  trailer or the outputs. When the server refuses a change, the error message is the server's
  reason (for example the 12-hour limit for an event) instead of "Error: 400".
- `liveStreamRepository.regenerateStreamKey(libraryId, streamId)` issues a new stream key and
  returns the stream with it. The old key stops working at once. An encoder publishing to the
  stream is disconnected, and continues the same stream when it reconnects with the new key. The
  API refuses it for an ended stream and for a stream created by publishing with the library's
  stream key. The camera view picks up the new key by itself and continues the broadcast after a
  short break.
- `LiveStream.ingestEndpoints` lists where to publish over RTMP, RTMPS and SRT, each with a primary
  and a backup URL. `liveStreamRepository.getLiveIngestEndpoints(libraryId, liveStreamId)` reads
  them without the rest of the stream, or, without a stream ID, for the library's auto-create
  stream key. Append the stream key to the RTMP and RTMPS URLs; the SRT URLs already carry it, so
  their `toString()` hides everything after the `?`.
- The camera view can broadcast over RTMPS: set
  `liveIngestProtocol = LiveIngestProtocol.RTMPS` before going live. The video and the stream key
  are then encrypted on the way to Bunny (port 443), with the same primary/backup failover and dual
  publish as over RTMP. Plain RTMP stays the default.
- The camera view can broadcast over SRT: set `liveIngestProtocol = LiveIngestProtocol.SRT`. SRT
  resends lost packets within a fixed latency window instead of stalling, which helps on weak
  mobile networks. The view publishes to the stream's own SRT URLs (UDP port 8890), with the same
  failover, dual publish and recovery from a regenerated key as over RTMP. SRT to Bunny is not
  encrypted, and `liveIngestEndpoint` does not apply to it.

### Changed

- `updateLiveStream(libraryId, streamId, LiveStreamCreateRequest)` is deprecated in favour of the
  `LiveStreamPatch` version. It keeps working: it now sends the same non-null fields through the
  API's `PATCH` call, because the `PUT` it used is deprecated in the Stream API.
- `BunnyError.message` for an HTTP error now carries the server's reason when the response has one,
  for example "The maximum of 3 concurrent live streams was reached. Stop or delete an existing live
  stream before creating a new one." instead of "Client error : 429 Too Many Requests". Responses
  without a reason, and 401, 403 and 404, keep the old wording.
- Live stream outputs are sent and read as `outputs`, which replaced the deprecated `rtmpOutputs`
  in the Stream API. `LiveStream.rtmpOutputs` and `LiveStreamCreateRequest.rtmpOutputs` keep their
  names. Nothing to change in your app.
- `toString()` of `LiveStream` and `RtmpOutput` shows `***` instead of the stream key, so logging a
  stream, an output, a `LiveStreamCreateRequest` or a `LiveStreamPatch` no longer leaks keys. An
  empty key (a stream created by publishing to a library key) still shows as empty. Equality and
  the values you read are unchanged.
- Publishing from the camera view to a stream created with the library's stream key (its
  `streamKey` is empty) now fails with "…has no key of its own: publish with the library's key"
  instead of "…has no stream key yet", which suggested trying again later.

- Dependencies: Gson 2.15.0. Build requirements are unchanged: `compileSdk` 36, `minSdk` 26 and
  Kotlin 2.2 or newer.
- CMCD on media requests (the `?CMCD=` query on manifests and segments) is now CMCD v1, matching
  what the Bunny CDN reads: the `v=2` key is gone. Three keys are new: `br`, the encoded bitrate
  of the video or audio segment requested, `mtp`, the measured throughput, and `d`, the duration
  of an audio or video segment, read from its HLS playlist. `bl` and `mtp` are rounded to 100 ms
  and 100 kbps, as CTA-5004 requires, and the payload is encoded as an RFC 8941 dictionary. `su`
  (startup) now stays on through the init segments up to the first media segment, and comes back
  while the player rebuffers or seeks. `bs` (buffer starvation) is sent once per stall, on the
  first media segment request after it, and only once playback has started: startup, seeks and
  ads no longer count as stalls. Nothing to change in your app.

### Fixed

- A live stream with DVR reported its CMCD stream type as `st=e`. It now sends `st=l`, like any
  live stream, which is what Bunny's analytics expect.
- The recording of an ended live stream reported its CMCD content id as `vod-<streamId>`. It now
  sends the stream's own id, under which Bunny serves the recording.
- A player used without an SDK instance (no `BunnyStreamApi.initialize`) sent Media3's generic
  `BunnyStreamPlayer/<app version>` User-Agent on media requests, without the device model or the
  SDK version. It now sends the same User-Agent as an instance does.
- The SDK's HTTP log (logcat tag `BunnyLive/HTTP`, written in release builds too) showed stream
  keys from request and response bodies, for example when reading a live stream or saving its
  outputs. Keys now show as `***`, and SRT URLs, which carry the key, show only their host and
  port.
- On a playback-only instance (no API key), VOD failed with "Source error" on libraries that block
  requests without a referrer. The player settings request to `/videos/{id}/play` went out without
  the `Referer` header the other `/play` calls send, so the server answered 401 and the player had
  no video URL. It now sends `Referer: https://iframe.mediadelivery.net/`, as the iOS SDK does.
  Instances with a key were not affected, because the key authorizes the request. Nothing to
  change in your app.
  ([#91](https://github.com/BunnyWay/bunny-stream-android/issues/91))
- When the player settings could not be loaded, `BunnyStreamPlayer` started playback anyway with
  an empty video URL, so the real reason was replaced by "Source error" and a
  `MalformedURLException: no protocol` in logcat. The player now shows the settings error and
  passes it to `onPlaybackError`, the same way it reports a video that cannot be found. A video
  that was already playing in the same player stops instead of going on under the error.

## [4.2.1] - 2026-10-16

### Added

- `PlayerSettings` carries the library's Enterprise DRM settings: `widevineMinClientSecurityLevel`,
  `widevineSdOnlyForL3` and `maxSoftwareWidevineResolution`. All three have defaults, so code that
  builds `PlayerSettings` by hand keeps compiling.

### Changed

- The SDK's User-Agent starts with the platform's own one, the header Android's HTTP stack sends
  by default, and adds the device type after the SDK version:
  `Dalvik/2.1.0 (Linux; U; Android 15; Pixel 8 Build/AP4A.250105.002) bunny-stream-android/4.2.1 (mobile)`.
  The type is `mobile`, `tablet` or `tv`. An integrator suffix still comes last, e.g.
  `... bunny-stream-android/4.2.1 (mobile) bunny-stream-react-native/1.0.0`. It goes on API calls,
  uploads and media requests alike, so standard User-Agent parsers see the OS and the device, and
  Bunny's analytics can tell mobile traffic apart. Nothing to change in your app. If your own code
  matched the whole header against `bunny-stream-android/<version>`, look for that token inside
  the header instead.

### Fixed

- Videos from a library with Enterprise DRM set to "SD only for L3" failed on Widevine L3 devices
  (emulators and many cheaper phones) with `ERROR_CODE_DECODING_FAILED`. The SDK ignored
  `widevineSdOnlyForL3` and `maxSoftwareWidevineResolution` from `/play`, so the player picked the
  1080p rendition, which the license does not cover on L3. On L3 the player now stays at or below
  that resolution, and the quality menu only offers renditions that will play.
- A device below the library's minimum Widevine security level (`widevineMinClientSecurityLevel`,
  for example an L3 device on an L1-only library) showed a raw DRM error code. The player now
  checks the level before loading and shows "This video can't be played on this device" in all 31
  player languages. The reason goes to logcat.

## [4.2.0] - 2026-10-16

### Added

- Playback without an API key. `BunnyStreamApi.initialize(context, libraryId)` and
  `BunnyStreamApi.create(context, libraryId)` create a playback-only instance, and
  `BunnyStreamConfig.accessKey` is optional (`null` by default). The three-argument
  `initialize`/`create` accept a `null` key too. VOD and live playback, player settings, the
  live status poll, the heatmap, DRM, the pre-stream trailer and the ended stream's recording all
  work with the library id, the video or stream id and, on a token-authenticated library, the
  signed token. Apps that ship to viewers no longer have to carry a key that can manage the
  library. `BunnyStreamConfig.isPlaybackOnly` tells the two kinds of instance apart.
- On a playback-only instance every management call (listing, creating, editing, uploading,
  broadcasting, recording) fails with a terminal `BunnyError.InvalidState` that names the fix,
  without reaching the network.
- `BunnyStreamPlayer.onAdPlayingChanged` and `BunnyPlayerView.onAdPlayingChanged`, so a custom UI
  (`controlsEnabled = false`) can step aside during ads.
- `BunnyStreamPlayer.vastTagUrl` to use a different ad tag than the dashboard's for VOD, or an
  empty string for no ads.

### Changed

- The live player reads the stream's status from the public live `/play` endpoint, with the
  playback token, instead of the management `GET /live/{id}`. `LiveStreamRepository.pollLiveStream`
  gained `token`/`expires` parameters, and the stream it returns no longer carries the publisher's
  secrets (stream key, ingest URLs, live outputs); use `getLiveStream` for those. If the token
  expires while the stream is playing, the player stops polling and keeps playing instead of
  stopping with an error.
- `VideoRepository.fetchVideoHeatmap` gained `token`/`expires` parameters and reads the public
  `/play/heatmap` endpoint, with or without a key, instead of the management endpoint. Keys are
  segment indexes in timeline order, as before.
- If you implement `LiveStreamRepository` or `VideoRepository` yourself (a test fake, say), add the
  four-argument `pollLiveStream` and `fetchVideoHeatmap`. The two-argument forms stay, as default
  methods, so code compiled against 4.1 keeps working.
- `BunnyStreamConfig.accessKey` is now `String?`. Code that reads it as a non-null `String` needs a
  null check. A blank key is still rejected: pass `null` for playback only.
- `getCurrentPosition()` and `getDuration()` report the video during an ad break, not the ad.
- `BunnyStreamPlayer.playLiveUrl` takes an optional `vastTagUrl`, which defaults to the tag in the
  `playData` passed in. Apps calling it directly now get the stream's ads; pass `null` to play
  without them.
- CMCD telemetry is attached only to requests for the video's own host. Ad creatives load through
  the same data source and no longer receive the Bunny session data.

### Fixed

- The live player's status poll never started: `BunnyLiveStreamPlayer` delivered `ON_START`
  before `start()` had run and the view model dropped it, so a stream going live or ending was
  only noticed when playback happened to fail. The poll now starts as soon as the player does.
- The SDK could not be initialised without an API key. Since 2025 the TUS uploader demanded the
  key while the instance was being built, so `initialize(context, null, libraryId)` threw even
  though its signature accepted `null`, and 4.0 made the key a required `String`.
- Ads play again. The player passed the library's VAST tag to the engine but the Google IMA ads
  loader was never wired in, so every ad was skipped without a word in the log. VOD plays
  pre-rolls, skippable ads and VMAP mid- and post-rolls. Live plays a pre-roll before joining the
  live edge (once per stream, not again on refreshes or recovery), and the recording of an ended
  stream gets its own ads. A broken or empty tag never blocks the video. See the new
  [Ads guide](docs/guides/ads.md).
- During an ad the built-in controls, LIVE badge, watermark and speed badge stay out of the way,
  resume positions are not saved, and a `seekTo()` (such as the "continue watching" answer) is
  applied when the ad break ends instead of being dropped. The ad UI follows the video into
  fullscreen.

## [4.1.1] - 2026-10-12

### Changed

- Dependencies: appcompat 1.8.0, constraintlayout 2.2.2 and Ktor 3.5.2. Build requirements are
  unchanged: `compileSdk` 36, `minSdk` 26 and Kotlin 2.2 or newer.
- Documentation: the Kotlin requirement is stated as 2.2 or newer, which applies to 4.0.0 and later.
  The SDK's dependencies bring `kotlin-stdlib` 2.3 into the app, and that needs a Kotlin 2.2
  compiler. See [MIGRATING.md](MIGRATING.md) section 0.

## [4.1.0] - 2026-10-02

### Added

- `BunnyLiveStreamPlayer` supports `controlsEnabled` to hide native transport controls while keeping
  overlays such as countdown, trailer, offline thumbnail, live badge and error panel.
- `BunnyStreamPlayer` and `BunnyLiveStreamPlayer` support an optional client-side `PlayerWatermark`
  overlay with position, relative width, opacity and margin. The overlay is rendered by the
  player view itself, so it persists across detach/attach and carries into fullscreen; the image
  is fetched with the Bunny CDN Referer like every other image load.
- `BunnyStreamConfig` accepts an optional `BunnyStreamIntegrator`. The configured name/version is
  appended to the SDK's User-Agent on REST, upload (basic + TUS) and player media requests —
  including the pre-stream trailer. `BunnyPlayer.playVideo` takes an optional `userAgent` so the
  view reports the instance it plays from rather than always the process-default one.

## [4.0.1] - 2026-09-30

### Fixed

- `autoProgressTextColor` keeps the player time labels white with a dark shadow over the built-in
  controller gradient. This remains readable on bright, dark and mixed frames and over fullscreen
  letterbox bars. Manually selected text colors are preserved when entering fullscreen.

## [4.0.0] - 2026-09-10

The live streaming release, bundled with an architecture refactor. Existing integrations: see
[MIGRATING.md](MIGRATING.md).

Three things change in the public API: how results and failures are reported (one envelope, one
typed error taxonomy, uploads as a `Flow`), what the API is made of (domain models instead of the
OpenAPI generator's output), and how a session is held (an instance you own instead of process-wide
state). Every item below is a breaking API change, and nothing that was possible in 3.x is gone —
see [MIGRATING.md](MIGRATING.md) for before/after examples.

### Added

- Live streaming across the SDK:
  - `BunnyLiveStreamPlayer` composable: countdown for scheduled streams, looping muted pre-stream
    trailer, automatic connect when the stream goes live, DVR seeking with jump-to-live,
    automatic recovery after playback hiccups, switch to the recording after the stream ends.
  - Live broadcasting from the camera: set `liveStreamId` on `BunnyStreamCameraUpload` to
    broadcast to an existing stream, with automatic server-side start/stop, reconnect with
    primary/backup failover, connection badges and an opt-in simultaneous dual publish.
  - Live stream management (`liveStreamRepository`): create, schedule, update, delete, start,
    stop, status polling, ingest status, thumbnails.
- DASH support in the playback engine (manifest type detected from the URL; Bunny currently
  serves HLS).
- Chromecast casts to the Bunny Stream receiver application - the receiver the web player uses -
  so fMP4 HLS and Widevine-protected videos play on the TV with the dashboard's player theming
  applied. Audio track, caption and speed selections bridge to the cast session, and the receiver
  application can be overridden through the `net.bunny.cast.RECEIVER_APPLICATION_ID` manifest
  meta-data.
- Live player appearance follows the library's player settings from the Bunny dashboard
  (accent color, font, language, controls, compact mode).
- `BunnyStreamPlayer.controlsEnabled` — set it to `false` for a bare video surface and drive
  playback from your own UI. Everything below the chrome keeps working (DRM, resume positions,
  captions, CDN telemetry), and playback errors are still surfaced on screen and through
  `onPlaybackError`. Your UI takes over what the control bar drew, including the live badge, the
  cast button and the fullscreen and Picture-in-Picture entry points.
- Player state callbacks on `BunnyStreamPlayer`, so an app drawing its own controls can follow what
  the engine is doing: `onPlayingChanged`, `onMutedChanged`, `onLoadingChanged`,
  `onPlaybackSpeedChanged`, `onChaptersUpdated`, `onMomentsUpdated`, `onRetentionGraphUpdated` and
  `onPlayerTypeChanged` (Chromecast handover). Previously the player view held the engine's only
  listener slot and forwarded almost nothing, so a custom UI went stale - a speed selector would
  show 1× over a video the engine had restored to 0.25×.
- `playbackSpeed` (read and write), `getPlaybackSpeeds()`, `isMuted()`, `mute()` and `unmute()` on
  `BunnyStreamPlayer`. Speed and mute had no public entry point at all; the demo app was reaching
  into private fields with reflection to change them.
- Hosted API reference (Dokka) published from CI, plus task-oriented integration guides under
  `docs/guides/`.

- `BunnyResult<T>` — the result envelope returned by every management call: `Ok(value)` or
  `Err(BunnyError)`, with `getOrNull()`, `errorOrNull()`, `map` and `fold(onOk, onErr)`.
- `BunnyError` — typed error taxonomy (`Auth`, `NotFound`, `Http`, `Network`, `Decode`,
  `LocalFile`, `InvalidState`). Every variant exposes `httpStatus` and `isTerminal`, so callers no
  longer parse message strings to decide whether to retry.
- `UploadEvent` — the upload stream's event type (`Started`, `Progress`, `Completed`, `Cancelled`,
  `Failed`).
- `VideoUploader.continueUpload(libraryId, videoId, uri)` — picks an interrupted upload up from the
  offset the server already has instead of re-sending the file. Resumable (TUS) uploader only; the
  plain one fails the attempt with `BunnyError.InvalidState` rather than quietly restarting.
- `videoRepository` and `collectionRepository` on `BunnyStreamApi` — domain replacements for the
  generated `videosApi` and `collectionsApi`. Every method of both generated clients has an
  equivalent: 22 on `VideoRepository`, 5 on `CollectionRepository`, all `suspend` and returning
  `BunnyResult`.
- Domain models for the video surface: `Video`, `VideoList`, `VideoPlayData`, `VideoStatistics`,
  `VideoResolutionsInfo`, `VideoStorageSize`, `VideoCollection`, `VideoCollectionList`, plus
  `Caption`, `Chapter`, `Moment`, `MetaTag` and `TranscodingMessage`. They carry every field the
  generated DTOs did.
- Named enums where the generator emitted numbered ones: `TranscodingSeverity`, `TranscodingIssue`
  and `VideoCodec` replace `Severity._0..3`, `IssueCodes._0..11` and `EncoderOutputCodec._0..3`.
  Unknown values from a newer server map to `UNDEFINED` instead of failing to parse.
- **More than one library at a time.** `BunnyStreamApi.create(context, BunnyStreamConfig(...))`
  returns an instance that owns its credentials, HTTP client and uploads. Views take one through
  `bunny` (`BunnyStreamPlayer`, `BunnyStreamCameraUpload`, `BunnyLiveStreamPlayer`) and fall back to
  the default instance when it is not set. `StreamApi.release()` stops one instance's uploads
  without touching the others.
- `BunnyStreamConfig`, carrying `accessKey`, `libraryId` and `baseApi`. It rejects blank keys and
  non-positive library ids at construction, and its `toString` does not print the key.

### Changed

- **The session is an instance, not process-wide state.** `initialize`/`getInstance()` still work
  and now stand for a *default instance*. `BunnyStreamApi.libraryId` is removed — read
  `getInstance().libraryId`, or the `libraryId` of the instance you hold. The access key no longer
  goes into the generated client's static map; each instance authenticates through its own
  interceptor. See [MIGRATING.md](MIGRATING.md) section 1.
- `initialize` rejects a blank access key or a non-positive library id instead of accepting them and
  failing later with a `401`.
- `getInstance()` before `initialize` throws `IllegalStateException` naming what to call, rather
  than a bare `NullPointerException`.
- `StreamApi` gained `config` and `release()`, and `StreamCameraUploadView` gained `bunny`, so
  anything implementing those interfaces — a fake in a test, most likely — needs the new members.
- `BunnyLiveStreamPlayer` takes `bunny` before its `viewModel` parameter. Named arguments are
  unaffected; a call passing `viewModel` positionally is not.
- `release()` now frees what an instance holds rather than only dropping the reference, and an
  instance must not be used afterwards. Its repositories throw `IllegalStateException` instead of
  failing somewhere less obvious. Calling it twice is harmless.
- TUS resume state moved to a per-library store, so a resumable upload interrupted before the
  upgrade restarts instead of resuming. One-off; uploads started after the upgrade are unaffected.
- **Build requirements moved.** `compileSdk` 36 or higher, Kotlin 2.2 or newer, and core library
  desugaring enabled for `net.bunny:player`. `minSdk` stays at 26 and JDK stays at 17, so device
  reach is unchanged. See [MIGRATING.md](MIGRATING.md) section 0; all three are enforced by the
  build, not just documented.
- The toolchain moved with them: Gradle 9.5, Android Gradle plugin 9.3.1, Kotlin 2.2.20,
  openapi-generator 7.24.0, Dokka 2 in v2 mode. androidx, media3 1.10.1, ktor 3.5.0, RootEncoder
  2.7.2, gson and the TUS clients came up to current at the same time.

- `BunnyStreamApi.initialize` now requires a non-null `accessKey`. Passing null never worked
  (it crashed at runtime); the parameter type now says so.
- Implementation types that leaked into the public API (player widgets, recording internals)
  are now `internal` and no longer appear in the API reference.
- `SettingsRepository.fetchSettings` and `BunnyStreamApi.fetchPlayerSettings` return
  `BunnyResult<T>` instead of `Either<String, T>`. These were the only two Arrow-typed calls on
  the 3.x public API; everything added in 4.0.0 uses `BunnyResult` from the start.
- `VideoUploader.uploadVideo` is replaced by `startUpload(libraryId, uri): String` and
  `observeUpload(uploadId): Flow<UploadEvent>?`. An upload is now an addressable thing rather than a
  call: it runs inside the SDK, keeps going when the screen that started it is destroyed, and is
  observed, paused, cancelled and continued by its upload id. Several collectors may watch one at
  once, and abandoning a collector no longer stops the transfer. As in 3.x, uploads survive
  navigation but not the process.
- `PauseState` moved from `net.bunny.api.upload.service` to `net.bunny.api.upload.model`.
- `StreamApi` no longer exposes `videosApi` or `collectionsApi`. The generated OpenAPI client is
  an implementation detail; use the repositories. See
  [MIGRATING.md](MIGRATING.md) section 4 for the type-by-type mapping.
- `BunnyPlayer.playVideo` takes the domain `Video` instead of the generated `VideoModel`.
  `BunnyStreamPlayer.playVideo(videoId)` on the view is unchanged.
- Video dimensions and framerate read as `null` before transcoding has measured them, where the
  API reports `0` — a layout no longer computes an aspect ratio of `NaN` from a placeholder.
- Comma-separated API strings arrive as lists: `availableResolutions`, `outputCodecs` and a
  collection's `previewVideoIds`.
- `RecordingRepository` in the `:recording` module is now `internal`. It was public by accident —
  nothing in the documented API took one or handed one out. Recording goes through
  `StreamCameraUploadView`; `videoRepository.createVideo` covers the video record it was creating.
- Arrow is gone from the SDK entirely: no source imports it and the dependency is no longer
  declared in any module, so it cannot reach an integrator's classpath by any route.
- `UploadService`, its two implementations, `DefaultVideoUploader`, `FileInfo` and `StreamContent`
  are now `internal`.

### Fixed

- A rejected plain upload reports the failure. The non-success branch built an error value and
  discarded it, so an upload rejected with `401` emitted nothing and the UI stalled at its last
  percentage.
- Upload progress is measured against the file size reported by the content resolver rather than
  `InputStream.available()`, which under-reports on large files and made the percentage run ahead
  of the transfer.
- Resumable uploads resume. The TUS fingerprint keying an upload's stored offset was a fresh random
  UUID per attempt, so no offset could ever be matched and every retry restarted from zero. It is
  now derived from the library and video id, and `continueUpload` is the entry point that uses it.
- An upload always ends with a terminal event. Releasing the SDK instance, or a failure outside the
  transfer itself, used to close the stream silently and leave every observer waiting forever.
- A cancel that lands while a chunk is in flight reports `Cancelled` rather than the failure that
  chunk hit on the way down — the user pressed Cancel and should not get an error.
- `CancellationException` from a genuinely cancelled coroutine propagates instead of being reported
  as an upload outcome, restoring structured concurrency.
- Deleting a cancelled upload's video no longer runs on the scope being torn down, so cancelling and
  then releasing the SDK does not leave the partial video behind.
- The stream for the picked file is closed on every path, including failure and cancellation.
- Upload metadata is read before the stream is opened, so a file with unreadable metadata no longer
  leaks a file handle.
- A rejected mutation is reported as a failure. Bunny answers `HTTP 200` with `success = false` for
  validation errors and wrong-state requests; the video and collection repositories now surface
  that as a `BunnyError` instead of `Ok`.
- `setThumbnail` works. The generated client sends `Content-Type: application/octet-stream` with no
  body for the URL variant and threw before reaching the network, so every call failed.
- Creating a video that comes back without an id is a failure rather than a `Video` with an empty
  id. An empty id reached the camera's RTMP ingest URL, which published to nothing and lost the
  recording without reporting anything.
- The camera view records to the right library when it is inflated from XML. It read the library id
  when the view was constructed — for a view in a layout, before `initialize` had run — and kept
  `-1` for its whole life, so every recording went nowhere without an error.
- Composing `BunnyLiveStreamPlayer` before the SDK is initialised no longer crashes. Its view model
  reached for the SDK in its constructor, which threw from inside composition where the app could
  not catch it; the player shows an error panel instead.
- A blocked video says so instead of surfacing a raw player error. Any `HTTP 403` — geo-blocking,
  hotlink protection or a rejected token, which the CDN does not tell apart — now shows the
  localized "Video is not available", and so does a DNS-level geo block, where the CDN host
  resolves to a loopback sinkhole and the connection is refused before any status code exists. Both
  are terminal: the live player stops its poll loop rather than retrying a stream it will never be
  allowed to play.
- A device that lost its connection is told so. A playback failure media3 files under one of its
  connectivity codes, with no HTTP status and no sinkhole behind it, now shows the localized
  "No internet connection" instead of a raw `ERROR_CODE_IO_NETWORK_CONNECTION_FAILED` — the engine
  code still goes to logcat. The outage says nothing about the video, so it stays transient: the
  live player keeps retrying and `Retry` keeps working.
- The ended stream's recording picks up where it stopped. The recovery rebuild after a dropped
  connection started the player from scratch, so a viewer who came back online found the recording
  playing from the beginning instead of from the frame they were left on. The rebuild now resumes
  at the engine's last position, unless there is nothing to resume or the viewer had already
  reached the end.
- The live player's recording recovers from a playback error. Once a stream had ended, its `VodPlay`
  state was marked terminated and every recovery was dropped, so a network drop — or the roughly
  30-second window in which the recording is still being finalised and answers `404` — left the
  viewer on a frozen frame with a dead Play button. Network failures now retry unbounded and HTTP
  failures on the ended recording up to 12 attempts, and `play()` re-prepares an errored engine
  instead of leaving it idle.
- Two libraries no longer share TUS resume state. The store was one file per process keyed by a
  fingerprint of the uploaded file, so the same file uploaded from two libraries could resume into
  the wrong one.
- The library API key no longer reaches logcat. The Ktor client — used for player settings and
  plain uploads — logged full request headers, including `AccessKey` in clear text, on release
  builds as well. Both credential headers are redacted now, matching what the OkHttp path already
  did.
- The HTTP client behind player settings and plain uploads is closed when an instance is released.
  It owns a thread pool and a connection pool of its own and was never closed, so every
  `initialize` leaked one.

### Removed

- `UploadListener`, `UploadError`, `UploadRequest` (with `BasicUploadRequest` and `TusUploadRequest`)
  and `HttpStatusCodes`. `UploadError` is folded into `BunnyError`; see the mapping table in
  [MIGRATING.md](MIGRATING.md).
- `BunnyStreamApi.libraryId` and `BunnyStreamApi.baseApi`. Both were process-wide; read
  `getInstance().libraryId` and `getInstance().config.baseApi` — or the same properties of the
  instance you hold.

### Known gaps

- Uploads do not survive process death. Persist the `videoId` and the content URI (with a
  persistable URI permission) and call `continueUpload` on the next launch, or run the upload from
  a foreground service or `WorkManager` job.

## [3.3.1] - 2026-08-21

### Fixed

- Camera upload records again. The VOD ingest URL was built without the separator between the
  application and the stream name, so RootEncoder published to application `ingest?` with a stream
  name that had lost its required leading `?`. The ingest server rejected that, which created the
  video entry but ingested nothing and left every camera recording empty. The URL is now built as
  `<rtmpEndpoint>/??vid=<guid>&accessKey=<key>&lib=<libraryId>`, and a regression test runs it
  through RootEncoder's own parser.

## [3.3.0] - 2026-06-01

### Added

- Public `seekTo(position)` on the player.
- Auto-contrast option for the player's position/duration readout.

## [3.2.0] - 2026-02-10

### Added

- Secure playback: `playVideo` accepts `token` / `expires` for token-protected libraries.

### Changed

- RootEncoder upgraded to 2.6.6 (16 KB page size support).

### Removed

- Progress endpoint integration (replaced by local playback state APIs).

## [3.1.0] - 2025-12-22

### Added

- Video progress tracking and playback state APIs.

## [3.0.0] - 2025-09-18

### Added

- Android TV support.

### Fixed

- Player crash fix.

## [2.0.1] - 2025-08-13

### Added

- `Referer` headers on GetPlayData requests.
- Demo APK distribution to Firebase.

## [2.0.0] - 2025-08-08

First Maven Central release under the `net.bunny` group (`net.bunny:api`, `net.bunny:player`,
`net.bunny:recording`). Earlier tags (0.9.x, 1.0.1) covered project setup and publishing
plumbing.

## Release Notes Guidance

When preparing a release, move relevant items from `[Unreleased]` into a new version section:

```markdown
## [X.Y.Z] - YYYY-MM-DD

### Added

- Add ...
```

For SDK users, call out:

- public API changes,
- migration steps,
- dependency upgrades that may affect apps,
- playback, upload, recording, or Android TV behavior changes,
- security fixes.
