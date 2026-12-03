package com.ka.ksn;
import android.content.Context;
import android.util.Log;
import java.io.*;
import java.util.ArrayList;
import java.util.Arrays;

/** 人脸 签到 照片 存储 (学 "随地大小签": 先 把 人脸 照 存 进 应用, 最多 5 张, 签到 时 自动 取 一 张 上传).
 *  存 在 应用 私有 filesDir/ksn_face/. 设置 里 「拍/选 人脸 照」 添 加; 签到 自动 用. */
public class KsnFace {
  public static final String TAG="KSN-FACE";
  private static final int MAX=5;

  private static File dir(Context c){ File d=new File(c.getFilesDir(),"ksn_face"); if(!d.exists()) d.mkdirs(); return d; }

  /** 添 加 一 张 人脸 照 (base64, 可 带 data: 前缀) → 存 盘 (超 5 张 丢 最 旧). 返回 当前 张 数. */
  public static int add(Context ctx, String b64){
    try{
      b64=(b64==null?"":b64).trim();
      int i=b64.indexOf(","); if(i>=0 && b64.startsWith("data:")) b64=b64.substring(i+1);
      if(b64.length()<64){ Log.i(TAG,"add: 图片 太 小, 无 效"); return list(ctx).size(); }
      byte[] bytes=android.util.Base64.decode(b64, android.util.Base64.DEFAULT);
      File d=dir(ctx);
      File f=new File(d, "face_"+(System.currentTimeMillis()%100000000)+".jpg");
      FileOutputStream os=new FileOutputStream(f); os.write(bytes); os.close();
      ArrayList<File> all=list(ctx);
      while(all.size()>MAX){ File old=all.remove(0); old.delete(); }
      Log.i(TAG,"add face → "+f.getName()+" total="+list(ctx).size());
      return list(ctx).size();
    }catch(Throwable t){ Log.i(TAG,"add err "+t); return list(ctx).size(); }
  }
  /** 按 时间 从 旧 到 新 列 出 */
  public static ArrayList<File> list(Context ctx){
    File[] arr=dir(ctx).listFiles(); ArrayList<File> l=new ArrayList<File>();
    if(arr!=null){ for(File f:arr){ if(f!=null&&f.getName().startsWith("face_")) l.add(f); } }
    l.sort(new java.util.Comparator<File>(){ @Override public int compare(File a, File b){ return Long.compare(a.lastModified(), b.lastModified()); } });
    return l;
  }
  public static int count(Context ctx){ return list(ctx).size(); }
  /** 默认 用 第 几张 (0 起, 按 旧→新 排 的 下 标); -1=自动 用 最新. 存 ksn_user.json faceDefault. */
  public static int getDefaultIndex(Context ctx){
    try{ String raw=KsnConfig.load(ctx); if(raw!=null&&raw.length()>2){ org.json.JSONObject o=new org.json.JSONObject(raw); if(o.has("faceDefault")) return o.optInt("faceDefault",-1); } }catch(Throwable t){}
    return -1;
  }
  public static void setDefaultIndex(Context ctx, int i){
    try{ String raw=KsnConfig.load(ctx); org.json.JSONObject o=(raw!=null&&raw.length()>2)?new org.json.JSONObject(raw):new org.json.JSONObject(); o.put("faceDefault",i); KsnConfig.save(ctx,o.toString()); }catch(Throwable t){}
  }
  /** 取 默认 一张 人脸 照 的 base64 → 签到 自动 上 传. 优先 用 用户 选定 的 那 张 (faceDefault), 没 选 则 用 最 新. 没 有 返回 "". */
  public static String getDefaultB64(Context ctx){
    try{
      ArrayList<File> all=list(ctx); if(all.isEmpty()) return "";
      int idx=getDefaultIndex(ctx);
      File f;
      if(idx>=0 && idx<all.size()) f=all.get(idx); else f=all.get(all.size()-1);
      byte[] b=new byte[(int)f.length()]; FileInputStream is=new FileInputStream(f); int r=0;
      while(r<b.length){ int x=is.read(b,r,b.length-r); if(x<0)break; r+=x; } is.close();
      return android.util.Base64.encodeToString(b, android.util.Base64.NO_WRAP);
    }catch(Throwable t){ return ""; }
  }
  public static void clear(Context ctx){ try{ for(File f:list(ctx)) f.delete(); }catch(Throwable t){} }
}
