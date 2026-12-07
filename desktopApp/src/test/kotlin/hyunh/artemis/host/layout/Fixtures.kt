package hyunh.artemis.host.layout

import hyunh.artemis.core.Insets
import hyunh.artemis.core.LayoutNode
import hyunh.artemis.core.Message
import hyunh.artemis.core.NodeKind
import hyunh.artemis.core.Rect
import hyunh.artemis.core.Screenshot
import hyunh.artemis.core.SemanticsAttributes
import hyunh.artemis.core.ViewAttributes
import hyunh.artemis.core.Visibility
import hyunh.artemis.core.WindowCapture
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO

fun view(
    id: Int,
    parentId: Int,
    bounds: Rect,
    name: String = "View$id",
    visibility: Visibility = Visibility.Visible,
    resourceId: String? = null,
) = LayoutNode(
    id = id,
    parentId = parentId,
    kind = NodeKind.View,
    name = name,
    bounds = bounds,
    view = ViewAttributes(
        className = "android.view.$name",
        resourceId = resourceId,
        padding = Insets.ZERO,
        margin = null,
        visibility = visibility,
        alpha = 1f,
        background = null,
    ),
)

fun compose(id: Int, parentId: Int, bounds: Rect, semantics: SemanticsAttributes = SemanticsAttributes()) =
    LayoutNode(id, parentId, NodeKind.Compose, "Node", bounds, semantics = semantics)

fun window(title: String, bounds: Rect, vararg nodes: LayoutNode, screenshot: Screenshot? = null) =
    WindowCapture(title, bounds, screenshot, nodes.toList())

fun capture(requestId: Long, vararg windows: WindowCapture, notes: List<String> = emptyList()) =
    Message.LayoutCapture(requestId, capturedAtMs = 0, density = 2f, windows = windows.toList(), notes = notes)

/** A solid-color JPEG. */
fun jpeg(width: Int, height: Int): ByteArray {
    val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
    val graphics = image.createGraphics()
    graphics.color = java.awt.Color(0x33, 0x66, 0x99)
    graphics.fillRect(0, 0, width, height)
    graphics.dispose()
    return ByteArrayOutputStream().also { ImageIO.write(image, "jpg", it) }.toByteArray()
}

val SCREEN = Rect(0, 0, 1080, 2400)
