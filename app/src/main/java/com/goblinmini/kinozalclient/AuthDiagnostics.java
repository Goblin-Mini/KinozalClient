package com.goblinmini.kinozalclient;

import android.content.Context;
import android.os.SystemClock;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Local bounded auth log; never stores credentials or cookie values. */
public final class AuthDiagnostics {
 private static final String FILE="kinozal_auth_diagnostics.txt";
 private static final int MAX=192*1024;
 private static final Object LOCK=new Object();
 private static final long START=SystemClock.elapsedRealtime();
 private static final ThreadPoolExecutor WRITER=new ThreadPoolExecutor(1,1,0L,TimeUnit.MILLISECONDS,
         new ArrayBlockingQueue<>(256),r->{Thread t=new Thread(r,"KTV-AuthDiagnostics");t.setDaemon(true);return t;},
         new ThreadPoolExecutor.DiscardOldestPolicy());
 private AuthDiagnostics(){}
 public static void log(Context c,String event,String details){
  if(c==null)return;
  final Context app=c.getApplicationContext();
  final String line=String.format(Locale.ROOT,"[%s] [+%d ms] AUTH %-26s %s%n",
          new SimpleDateFormat("yyyy-MM-dd HH:mm:ss",Locale.ROOT).format(new Date()),
          SystemClock.elapsedRealtime()-START,clean(event),clean(details));
  try{WRITER.execute(()->append(app,line));}catch(Exception ignored){}
 }
 public static String read(Context c){
  if(c==null)return "";
  synchronized(LOCK){File f=new File(c.getFilesDir(),FILE);if(!f.isFile())return "";
   try(FileInputStream in=new FileInputStream(f)){byte[] b=new byte[(int)Math.min(f.length(),MAX)];int n=in.read(b);return n<=0?"":new String(b,0,n,StandardCharsets.UTF_8);}
   catch(Exception e){return "";}
  }
 }
 public static String fileName(){return FILE;}
 private static void append(Context c,String s){
  synchronized(LOCK){File f=new File(c.getFilesDir(),FILE);try{
   byte[] add=s.getBytes(StandardCharsets.UTF_8),old=new byte[0];
   if(f.isFile()){int keep=(int)Math.min(f.length(),MAX-add.length);if(keep>0)try(FileInputStream in=new FileInputStream(f)){
    long skip=Math.max(0,f.length()-keep);while(skip>0){long n=in.skip(skip);if(n<=0)break;skip-=n;}
    old=new byte[keep];int off=0;while(off<keep){int n=in.read(old,off,keep-off);if(n<0)break;off+=n;}
    if(off!=keep)old=java.util.Arrays.copyOf(old,off);
   }}
   try(FileOutputStream out=new FileOutputStream(f,false)){out.write(old);out.write(add,0,Math.min(add.length,MAX));out.flush();}
  }catch(Exception ignored){}}
 }
 private static String clean(String s){
  if(s==null)return "";
  String v=s.replaceAll("(?i)(password|passwd|cookie|authorization|token|serial|session|secret|api[_-]?key)\\s*[:=]\\s*[^ ,;]+","$1=<redacted>");
  v=v.replaceAll("(?i)([?&](?:password|passwd|token|auth|authorization|cookie|session|key|serial)=)[^&#\\s]*","$1<redacted>");
  return v.replaceAll("[\\r\\n\\t]+"," ").trim();
 }
}
