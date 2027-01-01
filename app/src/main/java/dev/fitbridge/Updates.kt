package dev.fitbridge

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import kotlinx.coroutines.*
import org.json.JSONObject
import java.io.File
import java.net.URL
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection

private data class Release(val tag:String,val url:String,val size:Long,val digest:String)

internal fun newerFitVersion(tag:String, current:String):Boolean {
    fun parts(s:String) = s.removePrefix("v").split(".").map { it.toIntOrNull() ?: -1 }
    val a=parts(tag); val b=parts(current)
    if(a.size!=3 || b.size!=3 || (a+b).any{it<0}) return false
    for(i in a.indices) if(a[i]!=b[i]) return a[i]>b[i]
    return false
}

private fun <T> request(url:String, read:(java.io.InputStream)->T):T {
    val c=URL(url).openConnection() as HttpsURLConnection
    try {
        c.connectTimeout=12000
        c.readTimeout=25000
        c.setRequestProperty("User-Agent","FitBridge-Android")
        check(c.responseCode==200 && c.url.protocol=="https")
        return c.inputStream.use(read)
    } finally { c.disconnect() }
}

private fun latest(current:String):Release? {
    val json=request("https://api.github.com/repos/firuva/FitBridge/releases/latest"){
        JSONObject(it.bufferedReader().readText())
    }
    val tag=json.getString("tag_name")
    if(json.getBoolean("draft") || json.getBoolean("prerelease") || !newerFitVersion(tag,current)) return null
    val assets=json.getJSONArray("assets")
    val url="https://github.com/firuva/FitBridge/releases/download/$tag/app-release.apk"
    val asset=(0 until assets.length()).map{assets.getJSONObject(it)}
        .single{it.getString("browser_download_url")==url}
    val bytes=asset.getLong("size")
    require(bytes in 1L..200_000_000L)
    return Release(tag,url,bytes,asset.optString("digest",""))
}

@Suppress("DEPRECATION")
private suspend fun fetchApk(context:Context,r:Release,progress:(Int)->Unit):File {
    val dir=File(context.cacheDir,"releases").apply{mkdirs()}
    val temp=File.createTempFile("fit",".part",dir)
    val job=currentCoroutineContext()
    try {
        val sha=MessageDigest.getInstance("SHA-256")
        var total=0L
        request(r.url){input ->
            temp.outputStream().use{out ->
                val buffer=ByteArray(65536)
                while(true){
                    job.ensureActive()
                    val n=input.read(buffer)
                    if(n<0)break
                    total+=n
                    check(total<=r.size)
                    out.write(buffer,0,n)
                    sha.update(buffer,0,n)
                    progress((100*total/r.size).toInt())
                }
            }
        }
        check(total==r.size)
        val digest=sha.digest().joinToString(""){"%02x".format(it)}
        if(r.digest.isNotEmpty() && r.digest!="null") check(r.digest=="sha256:$digest")
        val file=File(dir,"$digest.apk")
        check(temp.renameTo(file))
        try {
            val pm=context.packageManager
            val installed=pm.getPackageInfo(context.packageName,PackageManager.GET_SIGNATURES)
            val apk=checkNotNull(pm.getPackageArchiveInfo(file.path,PackageManager.GET_SIGNATURES))
            val certs=installed.signatures.orEmpty().toSet()
            check(apk.packageName==context.packageName && apk.versionCode>installed.versionCode &&
                apk.versionName==r.tag.removePrefix("v") && certs.isNotEmpty() && certs==apk.signatures.orEmpty().toSet())
            return file
        } catch(e:Exception){file.delete();throw e}
    } finally {temp.delete()}
}

@Composable
internal fun UpdateBanner(){
    val ctx=LocalContext.current
    val scope=rememberCoroutineScope()
    val current=remember { ctx.packageManager.getPackageInfo(ctx.packageName,0).versionName.orEmpty() }
    val prefs=remember {ctx.getSharedPreferences("updates",Context.MODE_PRIVATE)}
    var release by remember { mutableStateOf<Release?>(null) }
    var busy by remember {mutableStateOf(false)}
    var status by remember {mutableStateOf("")}
    var ready by remember {mutableStateOf<File?>(null)}
    fun install(){
        val file=ready?:return
        try {
            check(file.isFile)
            val uri=FileProvider.getUriForFile(ctx,ctx.packageName+".updates",file)
            ctx.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri,"application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
            status="Установку подтвердите в Android"
        } catch(_:Exception){ready=null;status="Не удалось открыть APK. Повторите загрузку"}
    }
    val permission=rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()){
        if(ctx.packageManager.canRequestPackageInstalls()) install() else status="Для установки разрешите обновления из FitBridge"
    }
    fun offer(){
        if(ctx.packageManager.canRequestPackageInstalls()) install()
        else try {
            permission.launch(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,Uri.parse("package:"+ctx.packageName)))
        } catch(_:Exception){status="Разрешите установку из FitBridge в настройках Android"}
    }
    LaunchedEffect(current){
        val now=System.currentTimeMillis()
        if(now-prefs.getLong("later",0) in 0L until 86400000L)return@LaunchedEffect
        try {release=withContext(Dispatchers.IO){latest(current)}}
        catch(e:CancellationException){throw e}
        catch(_:Exception){ /* An offline launch must not interrupt band control. */ }
    }
    val r=release?:return
    fun later(){
        prefs.edit().putLong("later",System.currentTimeMillis()).apply()
        release=null
    }
    androidx.compose.ui.window.Dialog(onDismissRequest={ if(!busy) later() }) {
    Surface(shape=MaterialTheme.shapes.large,color=MaterialTheme.colorScheme.primaryContainer,
        modifier=Modifier.fillMaxWidth().padding(vertical=4.dp)){
        Column(Modifier.padding(horizontal=16.dp,vertical=10.dp)){
            Text("Доступно обновление FitBridge "+r.tag,style=MaterialTheme.typography.titleMedium)
            Text(status.ifEmpty{"Сейчас $current · GitHub · "+(r.size/1_000_000.0).let{"%.1f".format(it)}+" МБ"},
                style=MaterialTheme.typography.bodySmall)
            if(busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top=8.dp))
            else Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                Button(onClick={
                    if(ready!=null)offer() else {
                        busy=true
                        scope.launch{
                            try {
                                ready=withContext(Dispatchers.IO){fetchApk(ctx,r){status="Загрузка: $it%"}}
                                status="APK проверен"
                                offer()
                            }catch(e:CancellationException){throw e}
                            catch(_:Exception){status="Ошибка загрузки или проверки APK. Попробуйте ещё раз"}
                            finally{busy=false}
                        }
                    }
                }){Text(if(ready!=null)"Установить" else "Обновить")}
                TextButton(onClick={later()}){Text("Позже")}
            }
        }
    }
}
}
