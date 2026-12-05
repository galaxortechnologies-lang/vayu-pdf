package com.example

import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
import android.provider.MediaStore
import android.util.Base64
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.FileProvider
import androidx.core.view.WindowCompat
import com.example.ui.theme.MyApplicationTheme
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

class MainActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    @Suppress("DEPRECATION")
    window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
    enableEdgeToEdge()
    WindowCompat.getInsetsController(window, window.decorView).apply {
      isAppearanceLightStatusBars = true
      isAppearanceLightNavigationBars = true
    }
    setContent {
      MyApplicationTheme {
        PdfStudioScreen(activity = this)
      }
    }
  }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun PdfStudioScreen(activity: ComponentActivity) {
  var isDarkUi by remember { mutableStateOf(false) }
  val shellBg = if (isDarkUi) Color(0xFF070B14) else Color(0xFFEEF1F7)

  var webViewRef by remember { mutableStateOf<WebView?>(null) }
  var pendingFileCallback by remember { mutableStateOf<ValueCallback<Array<Uri>>?>(null) }
  var pendingSaveBytes by remember { mutableStateOf<ByteArray?>(null) }
  var pendingSaveName by remember { mutableStateOf("document.pdf") }

  val multiFilePicker =
    rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
      pendingFileCallback?.onReceiveValue(uris.toTypedArray())
      pendingFileCallback = null
    }

  val singleFilePicker =
    rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
      pendingFileCallback?.onReceiveValue(if (uri != null) arrayOf(uri) else emptyArray())
      pendingFileCallback = null
    }

  val saveAsDocumentLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { uri ->
      val bytes = pendingSaveBytes
      val name = pendingSaveName
      pendingSaveBytes = null
      if (uri != null && bytes != null) {
        try {
          activity.contentResolver.openOutputStream(uri)?.use { out ->
            out.write(bytes)
            out.flush()
          }
          val escaped = name.replace("'", "\\'")
          webViewRef?.evaluateJavascript(
            "window.VayuHost && window.VayuHost.onNativeSaveResult(true, 'Saved $escaped to chosen folder');",
            null,
          )
        } catch (e: Exception) {
          val msg = (e.message ?: "Write error").replace("'", "\\'")
          webViewRef?.evaluateJavascript(
            "window.VayuHost && window.VayuHost.onNativeSaveResult(false, '$msg');",
            null,
          )
        }
      }
    }

  BackHandler {
    val wv = webViewRef
    if (wv != null) {
      wv.evaluateJavascript("(window.VayuHost && window.VayuHost.handleBackPress()) ? '1' : '0'") { res ->
        if (res != "\"1\"" && res != "1") {
          activity.finish()
        }
      }
    } else {
      activity.finish()
    }
  }

  Box(
    modifier =
      Modifier
        .fillMaxSize()
        .background(shellBg)
        .windowInsetsPadding(WindowInsets.safeDrawing),
  ) {
    AndroidView(
      modifier = Modifier.fillMaxSize(),
      factory = { ctx ->
        WebView(ctx).apply {
          layoutParams =
            ViewGroup.LayoutParams(
              ViewGroup.LayoutParams.MATCH_PARENT,
              ViewGroup.LayoutParams.MATCH_PARENT,
            )
          settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            allowFileAccess = true
            allowContentAccess = true
            useWideViewPort = true
            loadWithOverviewMode = true
            cacheMode = WebSettings.LOAD_DEFAULT
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
          }

          addJavascriptInterface(
            AndroidPdfBridge(
              context = ctx,
              activity = activity,
              onThemeUpdate = { resolved ->
                val dark = resolved == "dark"
                isDarkUi = dark
                val controller =
                  WindowCompat.getInsetsController(activity.window, activity.window.decorView)
                controller.isAppearanceLightStatusBars = !dark
                controller.isAppearanceLightNavigationBars = !dark
              },
              onRequestSaveAs = { bytes, filename ->
                pendingSaveBytes = bytes
                pendingSaveName = filename
                saveAsDocumentLauncher.launch(filename)
              },
            ),
            "AndroidBridge",
          )

          webViewClient =
            object : WebViewClient() {
              override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?,
              ): Boolean {
                val url = request?.url?.toString() ?: return false
                return if (url.startsWith("file:///android_asset/")) {
                  false
                } else {
                  try {
                    ctx.startActivity(Intent(Intent.ACTION_VIEW, request.url))
                  } catch (_: Exception) {}
                  true
                }
              }

              override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                // Compose already pads WindowInsets.safeDrawing, so zero extra CSS inset padding is needed
                view?.evaluateJavascript(
                  "window.VayuHost && window.VayuHost.setSafeInsets(0, 0);",
                  null,
                )
              }
            }

          webChromeClient =
            object : WebChromeClient() {
              override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?,
              ): Boolean {
                pendingFileCallback?.onReceiveValue(null)
                pendingFileCallback = filePathCallback
                val allowMultiple =
                  fileChooserParams?.mode == FileChooserParams.MODE_OPEN_MULTIPLE
                val accept = fileChooserParams?.acceptTypes?.joinToString(",") ?: ""
                val mimeTypes =
                  when {
                    accept.contains("html", ignoreCase = true) ->
                      arrayOf("text/html", "application/xhtml+xml", "text/plain", "*/*")
                    accept.contains("image/", ignoreCase = true) && !accept.contains("pdf", ignoreCase = true) ->
                      arrayOf("image/jpeg", "image/png", "image/webp", "image/*")
                    accept.contains("pdf", ignoreCase = true) && !accept.contains("image/", ignoreCase = true) ->
                      arrayOf("application/pdf", "*/*")
                    else ->
                      arrayOf("*/*")
                  }
                if (allowMultiple) {
                  multiFilePicker.launch(mimeTypes)
                } else {
                  singleFilePicker.launch(mimeTypes)
                }
                return true
              }
            }

          loadUrl("file:///android_asset/pdf-studio.html")
          webViewRef = this
        }
      },
    )
  }
}

class AndroidPdfBridge(
  private val context: Context,
  private val activity: ComponentActivity,
  private val onThemeUpdate: (String) -> Unit,
  private val onRequestSaveAs: (ByteArray, String) -> Unit,
) {
  @JavascriptInterface
  fun saveFile(base64Data: String, filename: String, mimeType: String): String {
    return try {
      val bytes = Base64.decode(base64Data, Base64.DEFAULT)
      if (bytes.isEmpty()) return "ERR:Empty file data"

      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        val resolver = context.contentResolver
        val relPath = "${Environment.DIRECTORY_DOWNLOADS}/Vayu PDF"
        val dot = filename.lastIndexOf('.')
        val baseName = if (dot > 0) filename.substring(0, dot) else filename
        val ext = if (dot > 0) filename.substring(dot) else ""
        val uniqueName = "${baseName}_${System.currentTimeMillis().toString().takeLast(4)}$ext"

        val values =
          ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, uniqueName)
            put(MediaStore.Downloads.MIME_TYPE, mimeType)
            put(MediaStore.Downloads.RELATIVE_PATH, relPath)
            put(MediaStore.Downloads.IS_PENDING, 1)
          }
        val uri =
          resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: return "ERR:MediaStore insert failed"
        try {
          resolver.openOutputStream(uri)?.use { out ->
            out.write(bytes)
            out.flush()
          } ?: return "ERR:Cannot open output stream"
          values.clear()
          values.put(MediaStore.Downloads.IS_PENDING, 0)
          resolver.update(uri, values, null, null)
        } catch (writeErr: Exception) {
          resolver.delete(uri, null, null)
          return "ERR:${writeErr.message}"
        }
        "OK:Downloads/Vayu PDF/$uniqueName"
      } else {
        activity.runOnUiThread { onRequestSaveAs(bytes, filename) }
        "PICKER:$filename"
      }
    } catch (e: Exception) {
      "ERR:${e.message}"
    }
  }

  @JavascriptInterface
  fun saveFileAs(base64Data: String, filename: String) {
    try {
      val bytes = Base64.decode(base64Data, Base64.DEFAULT)
      if (bytes.isEmpty()) return
      activity.runOnUiThread { onRequestSaveAs(bytes, filename) }
    } catch (_: Exception) {}
  }

  @JavascriptInterface
  fun shareFile(base64Data: String, filename: String, mimeType: String) {
    try {
      val bytes = Base64.decode(base64Data, Base64.DEFAULT)
      val sharedDir = File(context.cacheDir, "shared").apply { mkdirs() }
      val outFile = File(sharedDir, filename)
      FileOutputStream(outFile).use { it.write(bytes) }
      val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", outFile)
      val intent =
        Intent(Intent.ACTION_SEND).apply {
          type = mimeType
          putExtra(Intent.EXTRA_STREAM, uri)
          addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
      activity.runOnUiThread {
        activity.startActivity(Intent.createChooser(intent, "Share $filename"))
      }
    } catch (_: Exception) {}
  }

  @JavascriptInterface
  fun printPdf(base64Data: String, jobName: String) {
    try {
      val bytes = Base64.decode(base64Data, Base64.DEFAULT)
      val sharedDir = File(context.cacheDir, "shared").apply { mkdirs() }
      val tempFile = File(sharedDir, "print_job.pdf")
      FileOutputStream(tempFile).use { it.write(bytes) }

      activity.runOnUiThread {
        val printManager = context.getSystemService(Context.PRINT_SERVICE) as? PrintManager
        printManager?.print(
          jobName,
          object : PrintDocumentAdapter() {
            override fun onLayout(
              oldAttributes: PrintAttributes?,
              newAttributes: PrintAttributes?,
              cancellationSignal: CancellationSignal?,
              callback: LayoutResultCallback?,
              extras: Bundle?,
            ) {
              if (cancellationSignal?.isCanceled == true) {
                callback?.onLayoutCancelled()
                return
              }
              val info =
                PrintDocumentInfo.Builder(jobName)
                  .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
                  .build()
              callback?.onLayoutFinished(info, true)
            }

            override fun onWrite(
              pages: Array<out PageRange>?,
              destination: ParcelFileDescriptor?,
              cancellationSignal: CancellationSignal?,
              callback: WriteResultCallback?,
            ) {
              try {
                FileInputStream(tempFile).use { input ->
                  FileOutputStream(destination?.fileDescriptor).use { output ->
                    input.copyTo(output)
                  }
                }
                callback?.onWriteFinished(arrayOf(PageRange.ALL_PAGES))
              } catch (e: Exception) {
                callback?.onWriteFailed(e.message)
              }
            }
          },
          null,
        )
      }
    } catch (_: Exception) {}
  }

  @JavascriptInterface
  fun onThemeChanged(resolvedTheme: String) {
    activity.runOnUiThread { onThemeUpdate(resolvedTheme) }
  }
}
