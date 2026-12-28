package hyunh.artemis.proto

import hyunh.artemis.core.AppInfo
import hyunh.artemis.core.ComposableAttributes
import hyunh.artemis.core.CompositionStatus
import hyunh.artemis.core.DatabaseMessage
import hyunh.artemis.core.DeviceSettings
import hyunh.artemis.core.HttpBody
import hyunh.artemis.core.HttpHeader
import hyunh.artemis.core.Insets
import hyunh.artemis.core.LayoutNode
import hyunh.artemis.core.LiveOptions
import hyunh.artemis.core.Message
import hyunh.artemis.core.MessageCodec
import hyunh.artemis.core.NodeKind
import hyunh.artemis.core.PreferencesMessage
import hyunh.artemis.core.Rect
import hyunh.artemis.core.Screenshot
import hyunh.artemis.core.SemanticsAttributes
import hyunh.artemis.core.ViewAttributes
import hyunh.artemis.core.Visibility
import hyunh.artemis.core.WindowCapture

/** Serializes core's [Message] into the `.proto` [Envelope]. The SDK and the Host use the same instance. */
object ProtobufMessageCodec : MessageCodec {
    override fun encode(message: Message): ByteArray = when (message) {
        is Message.HostHello -> envelope {
            hostHello = hostHello {
                protocolVersion = message.protocolVersion
                hostVersion = message.hostVersion
            }
        }
        is Message.AppHello -> envelope {
            appHello = appHello {
                protocolVersion = message.protocolVersion
                appInfo = message.appInfo.toProto()
            }
        }
        is Message.Ping -> envelope { ping = ping { sequence = message.sequence } }
        is Message.Pong -> envelope { pong = pong { sequence = message.sequence } }
        is Message.NetworkRequest -> envelope {
            networkRequest = networkRequest {
                id = message.id
                startTimeMs = message.startTimeMs
                method = message.method
                url = message.url
                headers += message.headers.map { it.toProto() }
                message.body?.let { body = it.toProto() }
            }
        }
        is Message.NetworkResponse -> envelope {
            networkResponse = networkResponse {
                id = message.id
                statusCode = message.statusCode
                headers += message.headers.map { it.toProto() }
                message.body?.let { body = it.toProto() }
                durationMs = message.durationMs
            }
        }
        is Message.NetworkFailure -> envelope {
            networkFailure = networkFailure {
                id = message.id
                reason = message.reason
                durationMs = message.durationMs
            }
        }
        is Message.LayoutCaptureRequest -> envelope {
            layoutCaptureRequest = layoutCaptureRequest {
                requestId = message.requestId
                message.live?.let { live = it.toProto() }
            }
        }
        is Message.LayoutCapture -> envelope {
            layoutCapture = layoutCapture {
                requestId = message.requestId
                capturedAtMs = message.capturedAtMs
                density = message.density
                windows += message.windows.map { it.toProto() }
                notes += message.notes
                frame = message.frame
                composition = message.composition.toProto()
                message.settings?.let { settings = it.toProto() }
            }
        }
        is Message.LayoutCaptureFailed -> envelope {
            layoutCaptureFailed = layoutCaptureFailed {
                requestId = message.requestId
                reason = message.reason
            }
        }
        is Message.LayoutUnchanged -> envelope {
            layoutUnchanged = layoutUnchanged { requestId = message.requestId }
        }
        is Message.CompositionRecordingRequest -> envelope {
            compositionRecordingRequest = compositionRecordingRequest {
                enabled = message.enabled
                onRestart = message.onRestart
            }
        }
        is Message.CompositionRecordingState -> envelope {
            compositionRecordingState = compositionRecordingState {
                enabled = message.enabled
                onRestart = message.onRestart
                reason = message.reason.orEmpty()
            }
        }
        // Storage areas: each area converts its own messages into its single envelope field.
        is DatabaseMessage -> envelope { database = DatabaseCodec.encode(message) }
        is PreferencesMessage -> envelope { preferences = PreferencesCodec.encode(message) }
        Message.Unknown -> throw IllegalArgumentException("Message.Unknown only represents a received message and cannot be sent")
    }.toByteArray()

    /** @throws com.google.protobuf.InvalidProtocolBufferException if the bytes cannot be decoded */
    override fun decode(bytes: ByteArray): Message {
        val envelope = Envelope.parseFrom(bytes)
        return when (envelope.payloadCase) {
            Envelope.PayloadCase.HOST_HELLO -> with(envelope.hostHello) { Message.HostHello(protocolVersion, hostVersion) }
            Envelope.PayloadCase.APP_HELLO -> with(envelope.appHello) { Message.AppHello(protocolVersion, appInfo.toDomain()) }
            Envelope.PayloadCase.PING -> Message.Ping(envelope.ping.sequence)
            Envelope.PayloadCase.PONG -> Message.Pong(envelope.pong.sequence)
            Envelope.PayloadCase.NETWORK_REQUEST -> with(envelope.networkRequest) {
                Message.NetworkRequest(
                    id = id,
                    startTimeMs = startTimeMs,
                    method = method,
                    url = url,
                    headers = headersList.map { it.toDomain() },
                    body = if (hasBody()) body.toDomain() else null,
                )
            }
            Envelope.PayloadCase.NETWORK_RESPONSE -> with(envelope.networkResponse) {
                Message.NetworkResponse(
                    id = id,
                    statusCode = statusCode,
                    headers = headersList.map { it.toDomain() },
                    body = if (hasBody()) body.toDomain() else null,
                    durationMs = durationMs,
                )
            }
            Envelope.PayloadCase.NETWORK_FAILURE -> with(envelope.networkFailure) {
                Message.NetworkFailure(id = id, reason = reason, durationMs = durationMs)
            }
            Envelope.PayloadCase.LAYOUT_CAPTURE_REQUEST -> with(envelope.layoutCaptureRequest) {
                Message.LayoutCaptureRequest(requestId, live = if (hasLive()) live.toDomain() else null)
            }
            Envelope.PayloadCase.LAYOUT_CAPTURE -> with(envelope.layoutCapture) {
                Message.LayoutCapture(
                    requestId = requestId,
                    capturedAtMs = capturedAtMs,
                    density = density,
                    windows = windowsList.map { it.toDomain() },
                    notes = notesList,
                    frame = frame,
                    composition = composition.toDomain(),
                    settings = if (hasSettings()) settings.toDomain() else null,
                )
            }
            Envelope.PayloadCase.LAYOUT_CAPTURE_FAILED -> with(envelope.layoutCaptureFailed) {
                Message.LayoutCaptureFailed(requestId, reason)
            }
            Envelope.PayloadCase.LAYOUT_UNCHANGED -> Message.LayoutUnchanged(envelope.layoutUnchanged.requestId)
            Envelope.PayloadCase.COMPOSITION_RECORDING_REQUEST -> with(envelope.compositionRecordingRequest) {
                Message.CompositionRecordingRequest(enabled, onRestart)
            }
            Envelope.PayloadCase.COMPOSITION_RECORDING_STATE -> with(envelope.compositionRecordingState) {
                Message.CompositionRecordingState(enabled, onRestart, reason.ifEmpty { null })
            }
            // A payload added by a newer peer. Passed on so it can be ignored, per the backward-compatibility rule.
            Envelope.PayloadCase.DATABASE -> DatabaseCodec.decode(envelope.database)
            Envelope.PayloadCase.PREFERENCES -> PreferencesCodec.decode(envelope.preferences)
            Envelope.PayloadCase.PAYLOAD_NOT_SET, null -> Message.Unknown
        }
    }

    private fun AppInfo.toProto() = appInfo {
        packageName = this@toProto.packageName
        versionName = this@toProto.versionName
        versionCode = this@toProto.versionCode
        sdkVersion = this@toProto.sdkVersion
        features += this@toProto.features
    }

    private fun hyunh.artemis.proto.AppInfo.toDomain() =
        AppInfo(packageName, versionName, versionCode, sdkVersion, featuresList.toSet())

    private fun HttpHeader.toProto() = httpHeader {
        name = this@toProto.name
        value = this@toProto.value
        masked = this@toProto.masked
    }

    private fun hyunh.artemis.proto.HttpHeader.toDomain() = HttpHeader(name, value, masked)

    private fun HttpBody.toProto() = httpBody {
        data = com.google.protobuf.ByteString.copyFrom(this@toProto.data)
        totalSize = this@toProto.totalSize
        truncated = this@toProto.truncated
    }

    private fun hyunh.artemis.proto.HttpBody.toDomain() = HttpBody(data.toByteArray(), totalSize, truncated)

    // --- Layout. proto3 strings cannot be absent, so "none" is exchanged as an empty string.

    private fun LiveOptions.toProto() = liveOptions {
        afterFrame = this@toProto.afterFrame
        minIntervalMs = this@toProto.minIntervalMs
        settleMs = this@toProto.settleMs
        maxWaitMs = this@toProto.maxWaitMs
        screenshotScale = this@toProto.screenshotScale
    }

    private fun hyunh.artemis.proto.LiveOptions.toDomain() =
        LiveOptions(afterFrame, minIntervalMs, settleMs, maxWaitMs, screenshotScale)

    private fun WindowCapture.toProto() = windowCapture {
        title = this@toProto.title
        bounds = this@toProto.bounds.toProto()
        this@toProto.screenshot?.let { screenshot = it.toProto() }
        nodes += this@toProto.nodes.map { it.toProto() }
        composables += this@toProto.composables.map { it.toProto() }
    }

    private fun hyunh.artemis.proto.WindowCapture.toDomain() = WindowCapture(
        title = title,
        bounds = bounds.toDomain(),
        screenshot = if (hasScreenshot()) screenshot.toDomain() else null,
        nodes = nodesList.map { it.toDomain() },
        composables = composablesList.map { it.toDomain() },
    )

    private fun Screenshot.toProto() = screenshot {
        jpeg = com.google.protobuf.ByteString.copyFrom(this@toProto.jpeg)
        width = this@toProto.width
        height = this@toProto.height
        scale = this@toProto.scale
    }

    private fun hyunh.artemis.proto.Screenshot.toDomain() = Screenshot(jpeg.toByteArray(), width, height, scale)

    private fun LayoutNode.toProto() = layoutNode {
        id = this@toProto.id
        parentId = this@toProto.parentId
        kind = when (this@toProto.kind) {
            NodeKind.View -> hyunh.artemis.proto.NodeKind.NODE_KIND_VIEW
            NodeKind.Compose -> hyunh.artemis.proto.NodeKind.NODE_KIND_COMPOSE
            NodeKind.Composable -> hyunh.artemis.proto.NodeKind.NODE_KIND_COMPOSABLE
        }
        name = this@toProto.name
        bounds = this@toProto.bounds.toProto()
        this@toProto.view?.let { view = it.toProto() }
        this@toProto.semantics?.let { semantics = it.toProto() }
        key = this@toProto.key
        this@toProto.composable?.let { composable = it.toProto() }
    }

    private fun hyunh.artemis.proto.LayoutNode.toDomain() = LayoutNode(
        id = id,
        parentId = parentId,
        kind = when (kind) {
            hyunh.artemis.proto.NodeKind.NODE_KIND_COMPOSE -> NodeKind.Compose
            hyunh.artemis.proto.NodeKind.NODE_KIND_COMPOSABLE -> NodeKind.Composable
            else -> NodeKind.View
        },
        name = name,
        bounds = bounds.toDomain(),
        view = if (hasView()) view.toDomain() else null,
        semantics = if (hasSemantics()) semantics.toDomain() else null,
        key = key,
        composable = if (hasComposable()) composable.toDomain() else null,
    )

    private fun ComposableAttributes.toProto() = composableAttributes {
        file = this@toProto.file.orEmpty()
        line = this@toProto.line
        library = this@toProto.library
        semanticsNodeId = this@toProto.semanticsNodeId
    }

    private fun hyunh.artemis.proto.ComposableAttributes.toDomain() =
        ComposableAttributes(file = file.ifEmpty { null }, line = line, library = library, semanticsNodeId = semanticsNodeId)

    private fun CompositionStatus.toProto(): hyunh.artemis.proto.CompositionStatus = when (this) {
        CompositionStatus.Unspecified -> hyunh.artemis.proto.CompositionStatus.COMPOSITION_STATUS_UNSPECIFIED
        CompositionStatus.Off -> hyunh.artemis.proto.CompositionStatus.COMPOSITION_STATUS_OFF
        CompositionStatus.Recorded -> hyunh.artemis.proto.CompositionStatus.COMPOSITION_STATUS_RECORDED
        CompositionStatus.Partial -> hyunh.artemis.proto.CompositionStatus.COMPOSITION_STATUS_PARTIAL
        CompositionStatus.NotRecorded -> hyunh.artemis.proto.CompositionStatus.COMPOSITION_STATUS_NOT_RECORDED
        CompositionStatus.NoCompose -> hyunh.artemis.proto.CompositionStatus.COMPOSITION_STATUS_NO_COMPOSE
    }

    // A value added by a newer SDK reads as Unspecified.
    private fun hyunh.artemis.proto.CompositionStatus.toDomain(): CompositionStatus = when (this) {
        hyunh.artemis.proto.CompositionStatus.COMPOSITION_STATUS_OFF -> CompositionStatus.Off
        hyunh.artemis.proto.CompositionStatus.COMPOSITION_STATUS_RECORDED -> CompositionStatus.Recorded
        hyunh.artemis.proto.CompositionStatus.COMPOSITION_STATUS_PARTIAL -> CompositionStatus.Partial
        hyunh.artemis.proto.CompositionStatus.COMPOSITION_STATUS_NOT_RECORDED -> CompositionStatus.NotRecorded
        hyunh.artemis.proto.CompositionStatus.COMPOSITION_STATUS_NO_COMPOSE -> CompositionStatus.NoCompose
        else -> CompositionStatus.Unspecified
    }

    private fun ViewAttributes.toProto() = viewAttributes {
        className = this@toProto.className
        resourceId = this@toProto.resourceId.orEmpty()
        padding = this@toProto.padding.toProto()
        this@toProto.margin?.let { margin = it.toProto() }
        visibility = when (this@toProto.visibility) {
            Visibility.Visible -> hyunh.artemis.proto.Visibility.VISIBILITY_VISIBLE
            Visibility.Invisible -> hyunh.artemis.proto.Visibility.VISIBILITY_INVISIBLE
            Visibility.Gone -> hyunh.artemis.proto.Visibility.VISIBILITY_GONE
        }
        alpha = this@toProto.alpha
        background = this@toProto.background.orEmpty()
    }

    private fun hyunh.artemis.proto.ViewAttributes.toDomain() = ViewAttributes(
        className = className,
        resourceId = resourceId.ifEmpty { null },
        padding = padding.toDomain(),
        margin = if (hasMargin()) margin.toDomain() else null,
        visibility = when (visibility) {
            hyunh.artemis.proto.Visibility.VISIBILITY_INVISIBLE -> Visibility.Invisible
            hyunh.artemis.proto.Visibility.VISIBILITY_GONE -> Visibility.Gone
            else -> Visibility.Visible
        },
        alpha = alpha,
        background = background.ifEmpty { null },
    )

    private fun SemanticsAttributes.toProto() = semanticsAttributes {
        text += this@toProto.text
        contentDescription = this@toProto.contentDescription.orEmpty()
        testTag = this@toProto.testTag.orEmpty()
        role = this@toProto.role.orEmpty()
        properties += this@toProto.properties.map { (k, v) -> property { key = k; value = v } }
    }

    private fun hyunh.artemis.proto.SemanticsAttributes.toDomain() = SemanticsAttributes(
        text = textList,
        contentDescription = contentDescription.ifEmpty { null },
        testTag = testTag.ifEmpty { null },
        role = role.ifEmpty { null },
        properties = propertiesList.map { it.key to it.value },
    )

    private fun Rect.toProto() = rect { left = this@toProto.left; top = this@toProto.top; right = this@toProto.right; bottom = this@toProto.bottom }

    private fun hyunh.artemis.proto.Rect.toDomain() = Rect(left, top, right, bottom)

    private fun Insets.toProto() = insets { left = this@toProto.left; top = this@toProto.top; right = this@toProto.right; bottom = this@toProto.bottom }

    private fun hyunh.artemis.proto.Insets.toDomain() = Insets(left, top, right, bottom)

    private fun DeviceSettings.toProto() = deviceSettings {
        val from = this@toProto
        fontScale = from.fontScale
        from.boldText?.let { boldText = it }
        widthPx = from.widthPx
        heightPx = from.heightPx
        widthDp = from.widthDp
        heightDp = from.heightDp
        smallestWidthDp = from.smallestWidthDp
        densityDpi = from.densityDpi
        defaultDensityDpi = from.defaultDensityDpi ?: 0
        darkMode = from.darkMode
        locale = from.locale
        rtl = from.rtl
        from.statusBar?.let { statusBar = it.toProto() }
        from.navigationBar?.let { navigationBar = it.toProto() }
        from.cutout?.let { cutout = it.toProto() }
    }

    private fun hyunh.artemis.proto.DeviceSettings.toDomain() = DeviceSettings(
        fontScale = fontScale,
        boldText = if (hasBoldText()) boldText else null,
        widthPx = widthPx,
        heightPx = heightPx,
        widthDp = widthDp,
        heightDp = heightDp,
        smallestWidthDp = smallestWidthDp,
        densityDpi = densityDpi,
        defaultDensityDpi = defaultDensityDpi.takeIf { it > 0 },
        darkMode = darkMode,
        locale = locale,
        rtl = rtl,
        statusBar = if (hasStatusBar()) statusBar.toDomain() else null,
        navigationBar = if (hasNavigationBar()) navigationBar.toDomain() else null,
        cutout = if (hasCutout()) cutout.toDomain() else null,
    )
}
