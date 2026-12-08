# Keep WebView JS bridge methods
-keepclassmembers class de.crazymine.unityspark.MainActivity$SparkJsBridge {
    @android.webkit.JavascriptInterface <methods>;
}
