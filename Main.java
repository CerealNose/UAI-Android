package ai.uai.mobile;

import android.app.*;
import android.os.*;
import android.webkit.*;
import android.graphics.Color;
import android.view.*;
import android.content.Context;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.*;

public class Main extends Activity {
    static { System.loadLibrary("uai"); }
    private native int infer(String file, byte[] prompt, int window, int threads);
    private native void cancel();
    private WebView web;
    private final ExecutorService pool = Executors.newSingleThreadExecutor();
    private final AtomicBoolean busy = new AtomicBoolean();
    private volatile boolean stop, dead;
    private final ByteArrayOutputStream answer = new ByteArrayOutputStream();
    private long first, last;
    private int tokens, input;
    private long[] SIZE;
    private String[] HASH, REPO;
    private JSONArray catalog;
    private String stagedName(int i){
        return i==0?"normal.gguf":i==1?"uncensored.gguf":"model"+i+".gguf";
    }
    private void loadCatalog(){
        try(InputStream in=getAssets().open("models.json")){
            ByteArrayOutputStream raw=new ByteArrayOutputStream();
            byte[] buf=new byte[8192]; int n;
            while((n=in.read(buf))!=-1)raw.write(buf,0,n);
            catalog=new JSONArray(raw.toString("UTF-8"));
            SIZE=new long[catalog.length()];HASH=new String[SIZE.length];REPO=new String[SIZE.length];
            for(int i=0;i<SIZE.length;i++){
                JSONObject m=catalog.getJSONObject(i);
                SIZE[i]=m.getLong("bytes");HASH[i]=m.getString("sha256");REPO[i]=m.getString("path");
            }
        }catch(Exception e){throw new IllegalStateException(e);}
    }
    private File file(int i,boolean partial){
        return new File(getFilesDir(),"model"+i+(partial?".part":".gguf"));
    }
    private ActivityManager.MemoryInfo memory(){
        ActivityManager.MemoryInfo m = new ActivityManager.MemoryInfo();
        ((ActivityManager)getSystemService(Context.ACTIVITY_SERVICE)).getMemoryInfo(m);
        return m;
    }
    private int threads(){ return Math.max(1,Math.min(4,Runtime.getRuntime().availableProcessors()/2)); }
    @Override public void onCreate(Bundle saved){
        super.onCreate(saved);loadCatalog();
        web=new WebView(this);
        web.setBackgroundColor(Color.rgb(9,9,9));
        android.widget.FrameLayout root=new android.widget.FrameLayout(this);
        root.setBackgroundColor(Color.rgb(9,9,9));
        root.addView(web);
        root.setOnApplyWindowInsetsListener((v,insets)->{
            v.setPadding(insets.getSystemWindowInsetLeft(),insets.getSystemWindowInsetTop(),
                insets.getSystemWindowInsetRight(),insets.getSystemWindowInsetBottom());
            return insets.consumeSystemWindowInsets();
        });
        setContentView(root);
        WebSettings cfg=web.getSettings();
        cfg.setAllowFileAccess(false);
        cfg.setAllowContentAccess(false);
        cfg.setBlockNetworkLoads(true);
        cfg.setJavaScriptEnabled(true);
        web.setWebViewClient(new WebViewClient(){
            @Override public boolean shouldOverrideUrlLoading(WebView w,WebResourceRequest r){return true;}
        });
        web.addJavascriptInterface(new Bridge(),"UAI");
        try(InputStream in=getAssets().open("mobile.html")){
            ByteArrayOutputStream html=new ByteArrayOutputStream();
            byte[] buf=new byte[8192];int n;
            while((n=in.read(buf))!=-1)html.write(buf,0,n);
            web.loadDataWithBaseURL("https://uai.invalid/",html.toString("UTF-8"),"text/html","UTF-8",null);
        } catch(IOException e){throw new IllegalStateException(e);}
    }
    @Override public void onBackPressed(){web.evaluateJavascript("goBack()",null);}
    @Override protected void onDestroy(){
        dead=true;stop=true;cancel();pool.shutdownNow();web.destroy();super.onDestroy();
    }
    private void event(String type,String text,double value){
        String js="receive("+JSONObject.quote(type)+","+JSONObject.quote(text)+","+value+")";
        runOnUiThread(()->{if(!dead)web.evaluateJavascript(js,null);});
    }
    public void piece(byte[] b,int count,int n){
        answer.write(b,0,b.length);
        long now=SystemClock.elapsedRealtime();
        if(count==1)first=now;
        tokens=count;input=n;
        if(count==1||now-last>=70){ last=now; stream(); }
    }
    private void stream(){
        double speed=(tokens-1)*1000.0/Math.max(1,SystemClock.elapsedRealtime()-first);
        event("reply",new String(answer.toByteArray(),StandardCharsets.UTF_8),Math.max(0,speed));
    }
    private volatile okhttp3.Call transfer;
    private final okhttp3.OkHttpClient client=new okhttp3.OkHttpClient.Builder()
        .dns(host->{
            java.util.List<InetAddress> ips=new java.util.ArrayList<>(okhttp3.Dns.SYSTEM.lookup(host));
            ips.sort((a,b)->Integer.compare(a.getAddress().length,b.getAddress().length));
            return ips;
        })
        .connectTimeout(10,TimeUnit.SECONDS).callTimeout(180,TimeUnit.SECONDS)
        .readTimeout(25,TimeUnit.SECONDS).followSslRedirects(false).build();
    private void download(int i) throws Exception{
        File part=file(i,true),target=file(i,false);
        File local=new File(getExternalFilesDir(null),stagedName(i));
        if(local.isFile() && local.length()==SIZE[i]){
            try(InputStream in=new FileInputStream(local);FileOutputStream out=new FileOutputStream(part)){
                byte[] buffer=new byte[524288];int n;long copied=0;
                while((n=in.read(buffer))!=-1){
                    if(stop)return;
                    copied+=n;
                    out.write(buffer,0,n);
                    if(copied%8388608==0)event("progress","Importing...",copied*100.0/SIZE[i]);
                }
            }
        }
        long start=part.length();
        if(getFilesDir().getUsableSpace()<SIZE[i]-start+150000000)throw new IOException("Free up more storage before downloading.");
        event("progress","Contacting Hugging Face...",start*100.0/SIZE[i]);
        while(!stop && start<SIZE[i]){
            long end=Math.min(SIZE[i]-1,start+33554431);
            okhttp3.Request request=new okhttp3.Request.Builder().url("https://huggingface.co/"+REPO[i])
                .header("Accept-Encoding","identity").header("Range","bytes="+start+"-"+end).build();
            transfer=client.newCall(request);
            try(okhttp3.Response c=transfer.execute()){
                int code=c.code();
                event("progress","Connected. Receiving model...",start*100.0/SIZE[i]);
                if(code==200 && start==0)end=SIZE[i]-1;
                else if(code!=206||!String.valueOf(c.header("Content-Range")).startsWith("bytes "+start+"-"))
                    throw new IOException("Download unavailable (HTTP "+code+"). Try again.");
                try(InputStream in=c.body().byteStream(); FileOutputStream out=new FileOutputStream(part,start>0)){
                    byte[] b=new byte[131072];int n;long tick=0;
                    while(!stop&&(n=in.read(b))!=-1){
                        start+=n;
                        if(start>SIZE[i])throw new IOException("Unexpected model size.");
                        out.write(b,0,n);
                        if(SystemClock.elapsedRealtime()-tick>300){
                            tick=SystemClock.elapsedRealtime();
                            event("progress",start/1000000+" / "+SIZE[i]/1000000+" MB",start*100.0/SIZE[i]);
                        }
                    }
                }
                if(!stop && start!=end+1)throw new IOException("Transfer interrupted. Tap resume to retry.");
            }finally{transfer=null;}
        }
        if(stop)return;
        if(part.length()!=SIZE[i])throw new IOException("Incomplete download. Tap resume to continue.");
        event("progress","Checking file integrity...",100);
        MessageDigest digest=MessageDigest.getInstance("SHA-256");
        try(InputStream in=new FileInputStream(part)){
            byte[] buf=new byte[262144];int n;
            while((n=in.read(buf))!=-1){if(stop)return;digest.update(buf,0,n);}
        }
        StringBuilder actual=new StringBuilder();
        for(byte b:digest.digest())actual.append(String.format(java.util.Locale.US,"%02x",b&255));
        if(!HASH[i].equals(actual.toString())){
            part.delete();throw new IOException("File failed verification. Download again.");
        }
        if(!part.renameTo(target))throw new IOException("Could not save the verified file.");
    }
    private void launch(int i,String prompt,int ctx){
        if(dead||i<0||i>=SIZE.length||!busy.compareAndSet(false,true))return;
        stop=false;
        runOnUiThread(()->{if(!dead)web.setKeepScreenOn(true);});
        pool.execute(()->{
            String result="done",message="";
            tokens=0;
            try{
                if(prompt==null){download(i);result="installed";}
                else{
                    if(ctx!=2048&&ctx!=4096&&ctx!=8192)throw new IOException("Invalid context.");
                    if(memory().lowMemory||memory().availMem<SIZE[i]+260000000L)throw new IOException("Low memory. Close other apps and try again.");
                    answer.reset();first=last=0;
                    int code=infer(file(i,false).getPath(),prompt.getBytes(StandardCharsets.UTF_8),ctx,threads());
                    if(tokens>0)stream();
                    if(code==-2)throw new IOException("Conversation too long. Start a new chat or raise context.");
                    if(code<0||tokens==0)throw new IOException("No reply. Try a smaller context or free some memory.");
                    message=input+" in + "+tokens+" out"+(code==1?" - Limit reached":"");
                }
            }catch(Exception e){result="error";message=e.getMessage()==null?"Please retry.":e.getMessage(); if(message.length()>135||message.contains("https://"))message="Network interrupted. Check your connection and resume."; }
            boolean canceled=stop;
            busy.set(false);
            event(canceled?"stopped":result,canceled?"Stopped":message,tokens);
            runOnUiThread(()->{if(!dead)web.setKeepScreenOn(false);});
        });
    }
    public final class Bridge {
        @JavascriptInterface public String info() throws JSONException{
            ActivityManager.MemoryInfo m=memory();
            JSONArray installed=new JSONArray(), partial=new JSONArray();
            for(int i=0;i<SIZE.length;i++){
                installed.put(file(i,false).length()==SIZE[i]);
                partial.put(file(i,true).length());
            }
            return new JSONObject().put("catalog",catalog).put("phone",Build.MANUFACTURER+" "+Build.MODEL)
                .put("chip",Build.VERSION.SDK_INT>=31?Build.SOC_MODEL:Build.HARDWARE)
                .put("cores",Runtime.getRuntime().availableProcessors()).put("threads",threads())
                .put("ram",m.totalMem).put("free",m.availMem).put("disk",getFilesDir().getUsableSpace())
                .put("installed",installed).put("partial",partial).toString();
        }
        @JavascriptInterface public void fetch(int i){launch(i,null,0);}
        @JavascriptInterface public void send(int i,String text,int ctx){launch(i,text,ctx);}
        @JavascriptInterface public void halt(){stop=true;cancel();okhttp3.Call c=transfer;if(c!=null)c.cancel();}
        @JavascriptInterface public boolean staged(int i){
            return i>=0&&i<SIZE.length&&new File(getExternalFilesDir(null),stagedName(i)).length()==SIZE[i];
        }
        @JavascriptInterface public void exit(){runOnUiThread(()->finish());}
        @JavascriptInterface public boolean remove(int i){return i>=0&&i<=1&&!busy.get()&&file(i,false).delete();}
    }
}



