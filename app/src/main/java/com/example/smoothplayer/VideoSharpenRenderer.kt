package com.example.smoothplayer

import android.graphics.SurfaceTexture
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.view.Surface
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.atomic.AtomicBoolean
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

class VideoSharpenRenderer(
    private val player: Player,
    private val onSurfaceReady: (Surface) -> Unit
) : GLSurfaceView.Renderer, SurfaceTexture.OnFrameAvailableListener {

    @Volatile
    var enhancerEnabled: Boolean = true

    @Volatile
    var sharpness: Float = 0.30f

    @Volatile
    var contrast: Float = 1.12f

    @Volatile
    var brightness: Float = 0.02f

    @Volatile
    var splitEnabled: Boolean = true

    @Volatile
    var splitPosition: Float = 0.5f

    private var rawVideoWidth: Int = 1920
    private var rawVideoHeight: Int = 1080
    private var rotationDegrees: Int = 0

    private var surfaceWidth: Int = 1
    private var surfaceHeight: Int = 1

    private var oesTextureId: Int = 0
    private var surfaceTexture: SurfaceTexture? = null
    private var outputSurface: Surface? = null
    private val frameAvailable = AtomicBoolean(false)

    private var programId: Int = 0
    private var aPositionLoc: Int = -1
    private var aTexCoordLoc: Int = -1
    private var uMvpMatrixLoc: Int = -1
    private var uTexMatrixLoc: Int = -1
    private var uVideoTexLoc: Int = -1
    private var uTexelSizeLoc: Int = -1
    private var uSharpnessLoc: Int = -1
    private var uContrastLoc: Int = -1
    private var uBrightnessLoc: Int = -1
    private var uViewportWidthLoc: Int = -1
    private var uSplitEnabledLoc: Int = -1
    private var uSplitPosLoc: Int = -1

    private val stMatrix = FloatArray(16).apply { Matrix.setIdentityM(this, 0) }
    private val mvpMatrix = FloatArray(16).apply { Matrix.setIdentityM(this, 0) }

    private val quadVertices = floatArrayOf(
        -1f,  1f, 0f, 1f,
        -1f, -1f, 0f, 0f,
         1f,  1f, 1f, 1f,
         1f, -1f, 1f, 0f
    )

    private val vertexBuffer: FloatBuffer = ByteBuffer
        .allocateDirect(quadVertices.size * Float.SIZE_BYTES)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()
        .put(quadVertices)
        .apply { position(0) }

    private val playerListener = object : Player.Listener {
        override fun onVideoSizeChanged(videoSize: VideoSize) {
            if (videoSize.width > 0 && videoSize.height > 0) {
                rawVideoWidth = videoSize.width
                rawVideoHeight = videoSize.height
                rotationDegrees = ((videoSize.unappliedRotationDegrees % 360) + 360) % 360
                updateMvpMatrix()
            }
        }
    }

    init {
        player.addListener(playerListener)
    }

    private fun effectiveVideoDimensions(): Pair<Float, Float> {
        val w = rawVideoWidth.coerceAtLeast(1).toFloat()
        val h = rawVideoHeight.coerceAtLeast(1).toFloat()
        return if (rotationDegrees == 90 || rotationDegrees == 270) {
            h to w
        } else {
            w to h
        }
    }

    private fun updateMvpMatrix() {
        val (vidW, vidH) = effectiveVideoDimensions()
        val videoAspect = vidW / vidH
        val viewAspect = surfaceWidth.coerceAtLeast(1).toFloat() / surfaceHeight.coerceAtLeast(1).toFloat()

        var scaleX = 1f
        var scaleY = 1f

        if (videoAspect > viewAspect) {
            scaleY = viewAspect / videoAspect
        } else if (videoAspect < viewAspect) {
            scaleX = videoAspect / viewAspect
        }

        val rotMatrix = FloatArray(16).apply {
            Matrix.setIdentityM(this, 0)
            if (rotationDegrees != 0) {
                Matrix.rotateM(this, 0, -rotationDegrees.toFloat(), 0f, 0f, 1f)
            }
        }

        val scaleMatrix = FloatArray(16).apply {
            Matrix.setIdentityM(this, 0)
            Matrix.scaleM(this, 0, scaleX, scaleY, 1f)
        }

        Matrix.multiplyMM(mvpMatrix, 0, scaleMatrix, 0, rotMatrix, 0)
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES20.glClearColor(0f, 0f, 0f, 1f)

        programId = createProgram(VERTEX_SHADER, FRAGMENT_SHADER)
        aPositionLoc = GLES20.glGetAttribLocation(programId, "aPosition")
        aTexCoordLoc = GLES20.glGetAttribLocation(programId, "aTexCoord")

        uMvpMatrixLoc = GLES20.glGetUniformLocation(programId, "uMvpMatrix")
        uTexMatrixLoc = GLES20.glGetUniformLocation(programId, "uTexMatrix")
        uVideoTexLoc = GLES20.glGetUniformLocation(programId, "uVideoTex")
        uTexelSizeLoc = GLES20.glGetUniformLocation(programId, "uTexelSize")
        uSharpnessLoc = GLES20.glGetUniformLocation(programId, "uSharpness")
        uContrastLoc = GLES20.glGetUniformLocation(programId, "uContrast")
        uBrightnessLoc = GLES20.glGetUniformLocation(programId, "uBrightness")
        uViewportWidthLoc = GLES20.glGetUniformLocation(programId, "uViewportWidth")
        uSplitEnabledLoc = GLES20.glGetUniformLocation(programId, "uSplitEnabled")
        uSplitPosLoc = GLES20.glGetUniformLocation(programId, "uSplitPos")

        oesTextureId = createExternalOesTexture()
        surfaceTexture = SurfaceTexture(oesTextureId).apply {
            setOnFrameAvailableListener(this@VideoSharpenRenderer)
        }
        outputSurface = Surface(surfaceTexture)
        onSurfaceReady(outputSurface!!)
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        surfaceWidth = width.coerceAtLeast(1)
        surfaceHeight = height.coerceAtLeast(1)
        GLES20.glViewport(0, 0, surfaceWidth, surfaceHeight)
        updateMvpMatrix()
    }

    override fun onDrawFrame(gl: GL10?) {
        if (frameAvailable.compareAndSet(true, false)) {
            surfaceTexture?.updateTexImage()
            surfaceTexture?.getTransformMatrix(stMatrix)
        }

        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        GLES20.glUseProgram(programId)

        val stride = 4 * Float.SIZE_BYTES
        vertexBuffer.position(0)
        GLES20.glVertexAttribPointer(aPositionLoc, 2, GLES20.GL_FLOAT, false, stride, vertexBuffer)
        GLES20.glEnableVertexAttribArray(aPositionLoc)

        vertexBuffer.position(2)
        GLES20.glVertexAttribPointer(aTexCoordLoc, 2, GLES20.GL_FLOAT, false, stride, vertexBuffer)
        GLES20.glEnableVertexAttribArray(aTexCoordLoc)

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTextureId)
        GLES20.glUniform1i(uVideoTexLoc, 0)
        GLES20.glUniformMatrix4fv(uMvpMatrixLoc, 1, false, mvpMatrix, 0)
        GLES20.glUniformMatrix4fv(uTexMatrixLoc, 1, false, stMatrix, 0)

        val (vidW, vidH) = effectiveVideoDimensions()
        GLES20.glUniform2f(uTexelSizeLoc, 1f / vidW, 1f / vidH)

        if (enhancerEnabled) {
            GLES20.glUniform1f(uSharpnessLoc, sharpness.coerceIn(0f, 1.5f))
            GLES20.glUniform1f(uContrastLoc, contrast.coerceIn(0.5f, 2.0f))
            GLES20.glUniform1f(uBrightnessLoc, brightness.coerceIn(-0.5f, 0.5f))
        } else {
            GLES20.glUniform1f(uSharpnessLoc, 0f)
            GLES20.glUniform1f(uContrastLoc, 1f)
            GLES20.glUniform1f(uBrightnessLoc, 0f)
        }

        GLES20.glUniform1f(uViewportWidthLoc, surfaceWidth.toFloat())
        GLES20.glUniform1i(uSplitEnabledLoc, if (enhancerEnabled && splitEnabled) 1 else 0)
        GLES20.glUniform1f(uSplitPosLoc, splitPosition.coerceIn(0.05f, 0.95f))

        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

        GLES20.glDisableVertexAttribArray(aPositionLoc)
        GLES20.glDisableVertexAttribArray(aTexCoordLoc)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, 0)
    }

    override fun onFrameAvailable(surfaceTexture: SurfaceTexture?) {
        frameAvailable.set(true)
    }

    fun release() {
        player.removeListener(playerListener)
        outputSurface?.release()
        outputSurface = null
        surfaceTexture?.release()
        surfaceTexture = null
        if (oesTextureId != 0) {
            GLES20.glDeleteTextures(1, intArrayOf(oesTextureId), 0)
            oesTextureId = 0
        }
        if (programId != 0) {
            GLES20.glDeleteProgram(programId)
            programId = 0
        }
    }

    private fun createExternalOesTexture(): Int {
        val textures = IntArray(1)
        GLES20.glGenTextures(1, textures, 0)
        val texId = textures[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texId)
        GLES20.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            GLES20.GL_TEXTURE_MIN_FILTER,
            GLES20.GL_LINEAR
        )
        GLES20.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            GLES20.GL_TEXTURE_MAG_FILTER,
            GLES20.GL_LINEAR
        )
        GLES20.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            GLES20.GL_TEXTURE_WRAP_S,
            GLES20.GL_CLAMP_TO_EDGE
        )
        GLES20.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            GLES20.GL_TEXTURE_WRAP_T,
            GLES20.GL_CLAMP_TO_EDGE
        )
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, 0)
        return texId
    }

    private fun loadShader(type: Int, shaderCode: String): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, shaderCode)
        GLES20.glCompileShader(shader)
        val compiled = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, compiled, 0)
        if (compiled[0] == 0) {
            val log = GLES20.glGetShaderInfoLog(shader)
            GLES20.glDeleteShader(shader)
            throw IllegalStateException("Shader compile error: $log")
        }
        return shader
    }

    private fun createProgram(vertexCode: String, fragmentCode: String): Int {
        val vShader = loadShader(GLES20.GL_VERTEX_SHADER, vertexCode)
        val fShader = loadShader(GLES20.GL_FRAGMENT_SHADER, fragmentCode)
        val program = GLES20.glCreateProgram()
        GLES20.glAttachShader(program, vShader)
        GLES20.glAttachShader(program, fShader)
        GLES20.glLinkProgram(program)
        val linked = IntArray(1)
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, linked, 0)
        if (linked[0] == 0) {
            val log = GLES20.glGetProgramInfoLog(program)
            GLES20.glDeleteProgram(program)
            throw IllegalStateException("Program link error: $log")
        }
        return program
    }

    companion object {
        private const val VERTEX_SHADER = """
            attribute vec4 aPosition;
            attribute vec2 aTexCoord;
            uniform mat4 uMvpMatrix;
            uniform mat4 uTexMatrix;
            varying vec2 vTexCoord;

            void main() {
                gl_Position = uMvpMatrix * aPosition;
                vec4 transformed = uTexMatrix * vec4(aTexCoord, 0.0, 1.0);
                vTexCoord = transformed.xy;
            }
        """

        private const val FRAGMENT_SHADER = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;

            varying vec2 vTexCoord;
            uniform samplerExternalOES uVideoTex;
            uniform vec2 uTexelSize;
            uniform float uSharpness;
            uniform float uContrast;
            uniform float uBrightness;
            uniform float uViewportWidth;
            uniform int uSplitEnabled;
            uniform float uSplitPos;

            vec3 applyEnhancement(vec3 baseColor) {
                vec3 top    = texture2D(uVideoTex, vTexCoord + vec2(0.0, -uTexelSize.y)).rgb;
                vec3 bottom = texture2D(uVideoTex, vTexCoord + vec2(0.0,  uTexelSize.y)).rgb;
                vec3 left   = texture2D(uVideoTex, vTexCoord + vec2(-uTexelSize.x, 0.0)).rgb;
                vec3 right  = texture2D(uVideoTex, vTexCoord + vec2( uTexelSize.x, 0.0)).rgb;

                vec3 edges = (4.0 * baseColor) - (top + bottom + left + right);
                vec3 sharpened = clamp(baseColor + (edges * uSharpness), 0.0, 1.0);
                vec3 adjusted = ((sharpened - 0.5) * uContrast) + 0.5 + uBrightness;
                return clamp(adjusted, 0.0, 1.0);
            }

            void main() {
                vec3 original = texture2D(uVideoTex, vTexCoord).rgb;

                if (uSplitEnabled == 0) {
                    vec3 enhancedFull = applyEnhancement(original);
                    gl_FragColor = vec4(enhancedFull, 1.0);
                    return;
                }

                float normX = gl_FragCoord.x / max(uViewportWidth, 1.0);
                float distToLine = abs(normX - uSplitPos);

                if (distToLine < (1.5 / max(uViewportWidth, 1.0))) {
                    gl_FragColor = vec4(0.22, 0.74, 0.97, 1.0);
                    return;
                }

                vec3 finalRgb = (normX < uSplitPos) ? original : applyEnhancement(original);
                gl_FragColor = vec4(finalRgb, 1.0);
            }
        """
    }
}