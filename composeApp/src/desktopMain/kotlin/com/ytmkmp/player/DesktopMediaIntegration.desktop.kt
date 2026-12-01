package com.ytmkmp.player

import java.awt.BasicStroke
import java.awt.Color
import java.awt.Image
import java.awt.MenuItem
import java.awt.PopupMenu
import java.awt.RenderingHints
import java.awt.SystemTray
import java.awt.TrayIcon
import java.awt.image.BufferedImage
import javax.imageio.ImageIO

/**
 * Registers a native desktop System Tray controller (when supported by the OS)
 * providing Play/Pause, Next, Previous, Show Window, and Exit actions.
 */
class DesktopTrayController(
    private val onPlayPause: () -> Unit,
    private val onNext: () -> Unit,
    private val onPrevious: () -> Unit,
    private val onShowWindow: () -> Unit,
    private val onExit: () -> Unit,
) {
    private var trayIcon: TrayIcon? = null
    private var trackLabelItem: MenuItem? = null
    private var playPauseItem: MenuItem? = null

    val isInstalled: Boolean get() = trayIcon != null

    fun install(): Boolean {
        if (!SystemTray.isSupported()) return false
        if (trayIcon != null) return true
        return runCatching {
            val tray = SystemTray.getSystemTray()
            val popup = PopupMenu()

            val trackItem = MenuItem("YCube Music").apply { isEnabled = false }
            val toggleItem = MenuItem("Phát / Tạm dừng").apply { addActionListener { onPlayPause() } }
            val nextItem = MenuItem("Bài tiếp theo").apply { addActionListener { onNext() } }
            val prevItem = MenuItem("Bài trước").apply { addActionListener { onPrevious() } }
            val showItem = MenuItem("Hiện cửa sổ").apply { addActionListener { onShowWindow() } }
            val exitItem = MenuItem("Quit (Thoát)").apply { addActionListener { onExit() } }

            popup.add(trackItem)
            popup.addSeparator()
            popup.add(toggleItem)
            popup.add(nextItem)
            popup.add(prevItem)
            popup.addSeparator()
            popup.add(showItem)
            popup.add(exitItem)

            val icon = TrayIcon(createTrayGlyph(), "YCube Music", popup).apply {
                isImageAutoSize = true
                addActionListener { onShowWindow() }
            }
            tray.add(icon)
            trayIcon = icon
            trackLabelItem = trackItem
            playPauseItem = toggleItem
            true
        }.getOrDefault(false)
    }

    fun updateState(trackTitle: String?, artist: String?, isPlaying: Boolean) {
        val icon = trayIcon ?: return
        runCatching {
            val summary = if (trackTitle != null) {
                "$trackTitle — ${artist.orEmpty()}"
            } else {
                "YCube Music"
            }
            icon.toolTip = summary
            trackLabelItem?.label = summary.take(48)
            playPauseItem?.label = if (isPlaying) "Tạm dừng" else "Phát tiếp"
        }
    }

    fun uninstall() {
        val icon = trayIcon ?: return
        runCatching { SystemTray.getSystemTray().remove(icon) }
        trayIcon = null
    }

    private fun createTrayGlyph(): Image {
        runCatching {
            DesktopTrayController::class.java.getResourceAsStream("/icon.png")?.use { stream ->
                return ImageIO.read(stream).getScaledInstance(32, 32, Image.SCALE_SMOOTH)
            }
        }
        val size = 32
        val img = BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB)
        val g = img.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.color = Color(0x10, 0xB9, 0x81)
        g.fillRoundRect(2, 2, size - 4, size - 4, 8, 8)
        g.color = Color(0x09, 0x09, 0x0B)
        g.stroke = BasicStroke(2.5f)
        val xs = intArrayOf(12, 23, 12)
        val ys = intArrayOf(9, 16, 23)
        g.fillPolygon(xs, ys, 3)
        g.dispose()
        return img
    }
}
