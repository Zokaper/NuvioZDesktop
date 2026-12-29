package com.nuvio.app.features.report

import androidx.compose.ui.awt.ComposeWindow
import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import java.awt.Window
import java.awt.image.BufferedImage

/** One of our windows as Windows itself would draw it, video included, whatever lies over it on the screen. */
internal object WindowPicture {
    private interface User32 : Library {
        fun GetWindowRect(window: Pointer, rect: IntArray): Boolean
        fun GetDC(window: Pointer?): Pointer?
        fun ReleaseDC(window: Pointer?, dc: Pointer): Int
        fun PrintWindow(window: Pointer, dc: Pointer, flags: Int): Boolean
    }

    private interface Gdi32 : Library {
        fun CreateCompatibleDC(dc: Pointer?): Pointer?
        fun CreateCompatibleBitmap(dc: Pointer, width: Int, height: Int): Pointer?
        fun SelectObject(dc: Pointer, thing: Pointer): Pointer?
        fun GetDIBits(dc: Pointer, bitmap: Pointer, first: Int, lines: Int, pixels: IntArray, info: IntArray, usage: Int): Int
        fun DeleteObject(thing: Pointer): Boolean
        fun DeleteDC(dc: Pointer): Boolean
    }

    private val isWindows = System.getProperty("os.name").orEmpty().startsWith("Windows", ignoreCase = true)
    private val user32 by lazy { Native.load("user32", User32::class.java) }
    private val gdi32 by lazy { Native.load("gdi32", Gdi32::class.java) }

    fun of(window: Window): BufferedImage? {
        if (!isWindows || window !is ComposeWindow) return null
        val handle = Pointer(window.windowHandle)
        val rect = IntArray(4)
        if (!user32.GetWindowRect(handle, rect)) return null
        val width = rect[2] - rect[0]
        val height = rect[3] - rect[1]
        if (width <= 0 || height <= 0) return null
        val screen = user32.GetDC(null) ?: return null
        val memory = gdi32.CreateCompatibleDC(screen)
        val bitmap = gdi32.CreateCompatibleBitmap(screen, width, height)
        try {
            if (memory == null || bitmap == null) return null
            val before = gdi32.SelectObject(memory, bitmap)
            val drawn = user32.PrintWindow(handle, memory, RENDER_FULL_CONTENT)
            before?.let { gdi32.SelectObject(memory, it) }
            if (!drawn) return null
            // BITMAPINFOHEADER: size, width, height (negative: first line on top), 1 plane of 32 bits, no compression.
            val info = IntArray(11).also { it[0] = 40; it[1] = width; it[2] = -height; it[3] = 1 or (32 shl 16) }
            val pixels = IntArray(width * height)
            if (gdi32.GetDIBits(memory, bitmap, 0, height, pixels, info, 0) == 0) return null
            return BufferedImage(width, height, BufferedImage.TYPE_INT_RGB).apply { setRGB(0, 0, width, height, pixels, 0, width) }
        } finally {
            bitmap?.let(gdi32::DeleteObject)
            memory?.let(gdi32::DeleteDC)
            user32.ReleaseDC(null, screen)
        }
    }

    private const val RENDER_FULL_CONTENT = 2
}
