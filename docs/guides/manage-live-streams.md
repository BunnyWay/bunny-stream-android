# Manage live streams

Create, schedule, start, stop and decorate live streams from your app through
`liveStreamRepository`.

## Prerequisites

- `net.bunny:api` dependency
- `BunnyStreamApi.initialize(...)` called, see [Getting started](getting-started.md)
- All repository methods are `suspend` - call them from a coroutine

```kotlin
val repo = BunnyStreamApi.getInstance().liveStreamRepository
```

Every method returns `BunnyResult<T>` — `Ok` with the value or `Err` with a typed
`BunnyError`. See [Handle errors](handle-errors.md) for the taxonomy and the terminal/transient
split.

## Create a stream

```kotlin
val result = repo.createLiveStream(
    libraryId = 12345L,
    request = LiveStreamCreateRequest(
        title = "Friday Q&A",                           // required by the API
        scheduledStartTime = "2026-08-01T18:00:00Z",    // optional, ISO 8601
        enableCountdown = true,                         // show a countdown before the start
        dvrEnabled = true,                              // viewers can pause and seek back
        dvrWindowSeconds = 1800,                        // how far back
        recordVod = true,                               // keep a recording after the stream ends
        preStreamTrailerVideoId = "trailer-video-guid", // optional, loops before the start
    ),
)
result.fold(
    onOk = { stream -> /* stream.id, stream.streamKey, stream.primaryIngestUrl */ },
    onErr = { error -> /* show error.message; error.isTerminal says whether to retry */ },
)
```

The created stream carries everything a broadcaster needs: `streamKey`, the ingest URLs for
RTMP, RTMPS and SRT (`ingestEndpoints`, see [Stream keys and ingest URLs](#stream-keys-and-ingest-urls))
and up to four restream outputs (`rtmpOutputs`).

### Events and 24/7 channels

`streamType` picks the kind of stream. Leave it null to use the library's default:

| | `LiveStreamType.EVENT` (default) | `LiveStreamType.CHANNEL` (24/7) |
|---|---|---|
| Publishing duration | Limited | Unlimited |
| VOD recording | Allowed | Never: `recordVod = true` is refused |
| Scheduled start and end | At most 12 hours apart | No limit |
| Publisher drops | Standard reconnect | Can reconnect with the same key for 12 hours |

```kotlin
repo.createLiveStream(
    libraryId,
    LiveStreamCreateRequest(
        title = "Lobby cam",
        streamType = LiveStreamType.CHANNEL,
        autoStartOnIngestDetected = true, // go RUNNING as soon as the encoder sends video
    ),
)
```

The type can change only before the stream has ever started and while no encoder is connected.

### Scheduled end

`scheduledEndTime` stops a running stream by itself, a few seconds after the time is reached,
through the normal stop (stop webhook, and a VOD when the stream records one). It must be in the
future and after `scheduledStartTime`. A stream that has not gone live by then is left alone.

## List, read, update, delete

```kotlin
repo.listLiveStreams(libraryId, page = 1, itemsPerPage = 20, search = "q&a")
repo.getLiveStream(libraryId, streamId)
repo.updateLiveStream(libraryId, streamId, LiveStreamPatch { title("New title") })
repo.deleteLiveStream(libraryId, streamId)
```

Deleting is permanent, but a recorded VOD survives the stream that produced it.

### Update

`updateLiveStream` takes a `LiveStreamPatch` and returns the updated stream. A field you don't set
stays as stored. Setting one of the removable fields to `null` removes it:

```kotlin
repo.updateLiveStream(
    libraryId,
    streamId,
    LiveStreamPatch {
        scheduledEndTime("2026-08-01T20:30:00Z") // move the end, also while the stream is live
        scheduledStartTime(null)                // stop auto-starting (also turns the countdown off)
        description(null)                       // clear the description
    },
)
```

The removable fields are `description`, `collectionId`, `scheduledStartTime`, `scheduledEndTime`,
`preStreamTrailerVideoId` and `outputs`. While a stream is `RUNNING` only the title, description
and end time can change.

When the server refuses a change, nothing is written and you get `BunnyError.Http` with status 400
and the server's reason as `message`. Examples: "StreamType can only be changed before the live
stream has started", or an event whose start and end are more than 12 hours apart.

`updateLiveStream(libraryId, streamId, LiveStreamCreateRequest)` is deprecated. It still works
(it now sends a patch of the non-null fields), but it can't remove a value.

## Stream keys and ingest URLs

`stream.ingestEndpoints` has a primary and a backup URL per protocol. `primaryIngestUrl` and
`backupIngestUrl` are the RTMP pair.

```kotlin
val key = stream.streamKey
val rtmp = stream.ingestEndpoints?.rtmp?.primary?.let { "$it/$key" }    // append the key
val rtmps = stream.ingestEndpoints?.rtmps?.primary?.let { "$it/$key" }  // the same, over TLS
val srt = stream.ingestEndpoints?.srt?.primary                          // already carries the key
```

`repo.getLiveIngestEndpoints(libraryId, streamId)` reads only the URLs. Without a stream ID it
answers for the library's auto-create stream key, a persistent key that creates a new live stream
each time an encoder publishes with it. Its RTMP and RTMPS URLs come back whether or not
auto-create is on; its SRT URLs are null when the library has no such key.

A stream created that way has an empty `streamKey`: it has no key of its own, and is published
with the library's key.

### Regenerate a key

```kotlin
repo.regenerateStreamKey(libraryId, streamId).fold(
    onOk = { stream -> /* stream.streamKey is the new key */ },
    onErr = { error -> /* 400 for an ended stream, or one created with the library's key */ },
)
```

The old key stops working at once. If the stream is live, its encoders are disconnected within a
few seconds. The stream does not end: an encoder that reconnects with the new key within the
reconnect window continues the same stream, recording and DVR window. The camera view from
[Go live from the camera](go-live-from-the-camera.md) does this by itself: it reads the new key
while reconnecting and is back on air after a few seconds.

## Start and stop

```kotlin
repo.startLiveStream(libraryId, streamId)  // PREVIEW -> RUNNING, viewers can watch
repo.stopLiveStream(libraryId, streamId)   // ends the stream; converts to VOD when recordVod is set
```

You only call these when driving a broadcast yourself (for example with an external encoder).
The camera view from [Go live from the camera](go-live-from-the-camera.md) starts and stops the
stream for you.

A stream's life: created (or scheduled) -> an encoder connects (PREVIEW) -> started (RUNNING) ->
stopped (ENDED, then VOD_PROCESSING when it records). An ended stream cannot be restarted.

## Watching the status

Poll with `pollLiveStream` when you need the state cheaply and repeatedly (a lobby screen, a
"stream starts soon" page):

```kotlin
when (val result = repo.pollLiveStream(libraryId, streamId)) {
    is BunnyResult.Ok -> render(result.value.status)
    is BunnyResult.Err ->
        if (result.isTerminal) stopPolling()   // 401/403/404/410: gone for good
        else Unit                              // transient (5xx, network): keep polling
}
```

The players do this internally; you rarely need it next to a player.

## Thumbnails

```kotlin
repo.listLiveStreamThumbnails(libraryId, streamId, limit = 24)  // generated preview thumbnails
repo.setLiveStreamThumbnail(libraryId, streamId, url)           // pick one
repo.uploadLiveStreamThumbnail(libraryId, streamId, bytes, "image/jpeg")  // or upload your own
repo.deleteLiveStreamThumbnail(libraryId, streamId, restoreLibraryDefault = true)
```

The thumbnail shows in the player before the stream starts and when the encoder disconnects.

## Pre-stream trailer

The trailer is a normal video from your library, referenced at create or update time through
`preStreamTrailerVideoId`. The player loops it (muted) before the stream starts; it takes
priority over the thumbnail.

## Gotchas

- `title` is required on create.
- Dates are ISO 8601 strings; include a timezone (`Z` or an offset).
- Restream outputs (`rtmpOutputs`, up to 4) are accepted by the API but the feature may not be
  enabled for your account yet; a non-empty list can be rejected server-side.

Working example: `LiveStreamsScreen` and `LiveStreamEditorScreen` in the
[demo app](https://github.com/BunnyWay/bunny-stream-android/blob/main/app/README.md).
