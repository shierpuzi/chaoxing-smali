package com.ka.ksn;

import android.content.Context;
import android.util.Log;
import java.security.MessageDigest;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * KSN 视频刷课 + 课程审计 (参考 oines/xxt-sign-android 的 StudyApi 思路, 嫁接到 KSN 注入的官方会话上)。
 *  - 课程列表   mycourse/backclazzdata
 *  - 视频状态   ananas/status/$objectId  → dtoken / duration
 *  - 视频心跳   mooc-ans/multimedia/log/a/$cpi/$dtoken?...(buildVideoEnc=MD5)
 *  - 课程审计   "还差什么" 汇总
 * 全部走学通 App 的登录 cookie (KsnSign.http), 不自己登录。默认 autoVideo=false, 不启用就不影响任何现有行为。
 * 缺 uid/fid 等会话字段时降级为日志提示 "需本人/真机确认", 绝不伪装完成 (对齐 xxt "缺口不算失败")。
 */
public class KsnVideo {
    private static final String TAG="KSN-VIDEO";
    private static final String VIDEO_REF="https://mooc1.chaoxing.com/ananas/modules/video/index.html?v=2025-0725-1842";

    public static class Course{ public String courseId="", classId="", cpi="", name=""; }
    public static class VideoJob{ public String objectId="", jobId="", otherInfo="", name=""; }
    public static class VStatus{ public String dtoken=""; public int duration=0; }

    /** 课程列表: backclazzdata → channelList[].content {id=classId, cpi, course.data[] {id, name}} */
    public static java.util.List<Course> listCourses(Context ctx){
        java.util.List<Course> out=new java.util.ArrayList<>();
        try{
            String ck=com.ka.ksn.KsnSign.ckPub(ctx);
            String r=com.ka.ksn.KsnSign.httpPub(ctx,"GET","https://mooc1-api.chaoxing.com/mycourse/backclazzdata?view=json&rss=1",null,ck);
            if(r==null || !r.trim().startsWith("{")){ Log.i(TAG,"listCourses 无有效返回 (需学通已登录)"); return out; }
            JSONArray channels=new JSONObject(r).optJSONArray("channelList");
            if(channels==null) return out;
            for(int i=0;i<channels.length();i++){
                JSONObject content=channels.optJSONObject(i); if(content==null) continue; content=content.optJSONObject("content"); if(content==null) continue;
                JSONObject courseObj=content.optJSONObject("course"); if(courseObj==null) continue;
                JSONArray data=courseObj.optJSONArray("data"); if(data==null) continue;
                String classId=content.optString("id"); String cpi=content.optString("cpi");
                for(int j=0;j<data.length();j++){ JSONObject co=data.optJSONObject(j); if(co==null) continue;
                    Course c=new Course(); c.courseId=co.optString("id"); c.classId=classId; c.cpi=cpi; c.name=co.optString("name");
                    if(c.name.length()==0) c.name=content.optString("name");
                    if(c.courseId.length()>0) out.add(c);
                }
            }
            Log.i(TAG,"listCourses "+out.size()+" 门课");
        }catch(Throwable t){ Log.i(TAG,"listCourses err "+t); }
        return out;
    }

    /** 某课的视频任务点 (knowledge/cards 里 jobid 存在且 job==true 的视频) */
    public static java.util.List<VideoJob> listVideoJobs(Context ctx, Course c){
        java.util.List<VideoJob> out=new java.util.ArrayList<>();
        try{
            String ck=com.ka.ksn.KsnSign.ckPub(ctx);
            String url="https://mooc1.chaoxing.com/mooc-ans/knowledge/cards?courseId="+c.courseId+"&classId="+c.classId+"&_="+System.currentTimeMillis();
            String r=com.ka.ksn.KsnSign.httpPub(ctx,"GET",url,null,ck);
            if(r==null) return out;
            JSONObject root=new JSONObject(r);
            JSONArray cards=root.optJSONArray("cards"); if(cards==null) cards=root.optJSONArray("attachments"); if(cards==null) return out;
            for(int i=0;i<cards.length();i++){
                JSONObject card=cards.optJSONObject(i); if(card==null) continue;
                String jobid=card.optString("jobid"); if(jobid.equals("null")||jobid.length()==0) continue;
                if(!card.optBoolean("job",false)) continue;
                String type=card.optString("type", card.optString("attType",""));
                if(!type.contains("video")&&!type.contains("Video")) continue;   // 只视频; 文档/音频另说
                VideoJob v=new VideoJob();
                v.jobId=jobid; v.objectId=card.optString("objectId", card.optString("oid",""));
                v.name=card.optString("title", card.optString("name",""));
                JSONObject att=card.optJSONObject("attachment"); if(att!=null){ v.objectId=v.objectId.length()>0?v.objectId:att.optString("id",""); v.otherInfo=att.optString("otherInfo",""); }
                if(v.objectId.length()>0) out.add(v);
            }
            Log.i(TAG,"listVideoJobs 课="+c.name+" → "+out.size()+" 个视频任务点");
        }catch(Throwable t){ Log.i(TAG,"listVideoJobs err "+t); }
        return out;
    }

    /** 视频状态: ananas/status/$objectId?k=$fid&flag=normal → dtoken + duration */
    public static VStatus videoStatus(Context ctx, String objectId, String fid){
        try{
            String ck=com.ka.ksn.KsnSign.ckPub(ctx);
            String url="https://mooc1.chaoxing.com/ananas/status/"+objectId+"?k="+(fid==null||fid.length()==0?"0":fid)+"&flag=normal";
            String r=com.ka.ksn.KsnSign.httpPub(ctx,"GET",url,null,ck);
            if(r==null) return null;
            JSONObject j=new JSONObject(r);
            if(!j.optString("status","").equals("success")) return null;
            VStatus s=new VStatus(); s.dtoken=j.optString("dtoken");
            s.duration=j.optInt("duration",0); if(s.duration<=0) s.duration=parseIntLoose(j.optString("duration"));
            if(s.dtoken.length()==0||s.duration<=0) return null;
            return s;
        }catch(Throwable t){ Log.i(TAG,"videoStatus err "+t); return null; }
    }
    private static int parseIntLoose(String s){ try{ return Integer.parseInt(s.trim()); }catch(Throwable t){ return 0; } }

    /** 心跳上报一次视频进度; isdrag=4 首次"秒完成", 3 正常看。返回 服务端 isPassed。 */
    public static boolean reportVideo(Context ctx, Course c, VideoJob j, String uid, int playingTime, int duration, int isdrag){
        try{
            VStatus st=videoStatus(ctx, j.objectId, "0");
            if(st==null){ Log.i(TAG,"reportVideo 无 dtoken/duration obj="+j.objectId); return false; }
            String dtoken=st.dtoken; if(duration<=0) duration=st.duration;
            String enc=buildVideoEnc(c.classId, uid, j.jobId, j.objectId, playingTime, duration);
            StringBuilder q=new StringBuilder();
            q.append("clazzId=").append(encode(c.classId));
            q.append("&playingTime=").append(playingTime);
            q.append("&duration=").append(duration);
            q.append("&clipTime=0_").append(duration);
            q.append("&objectId=").append(encode(j.objectId));
            q.append("&otherInfo=").append(encode(j.otherInfo==null?"":j.otherInfo));
            q.append("&courseId=").append(encode(c.courseId));
            q.append("&jobid=").append(encode(j.jobId));
            q.append("&userid=").append(encode(uid));
            q.append("&isdrag=").append(isdrag);
            q.append("&view=pc&enc=").append(enc);
            q.append("&dtype=Video&_t=").append(System.currentTimeMillis());
            String url="https://mooc1.chaoxing.com/mooc-ans/multimedia/log/a/"+(c.cpi.length()>0?c.cpi:"0")+"/"+dtoken+"?"+q;
            String ck=com.ka.ksn.KsnSign.ckPub(ctx);
            String r=com.ka.ksn.KsnSign.httpPub(ctx,"GET",url,null,ck);
            boolean passed=r!=null && r.contains("\"isPassed\"")&&r.contains("true");
            Log.i(TAG,"reportVideo "+j.name+" p="+playingTime+"/"+duration+" isPassed="+passed);
            return passed;
        }catch(Throwable t){ Log.i(TAG,"reportVideo err "+t); return false; }
    }

    /** xxt 同款 enc: MD5( [clazz][uid][job][obj][pt*1000][d_yHJ!$pdA~5][dur*1000][0_dur] ).
     *  注: 这里 MD5 是 学 通 服 务 端 协 议 要 求 的 签 名 (与 官 方 客 户 端 一 致, 换 其 他 算 法 会 被 拒), 非 安 全 用 途. */
    public static String buildVideoEnc(String clazzId, String uid, String jobId, String objectId, int playingTime, int duration){
        try{
            String plain="["+clazzId+"]["+uid+"]["+jobId+"]["+objectId+"]["+(playingTime*1000L)
              +"][d_yHJ!$pdA~5]["+(duration*1000L)+"][0_"+duration+"]";
            MessageDigest md=MessageDigest.getInstance("MD5");
            byte[] d=md.digest(plain.getBytes("UTF-8"));
            StringBuilder sb=new StringBuilder(); for(byte b:d) sb.append(String.format("%02x",b));
            return sb.toString();
        }catch(Throwable t){ return ""; }
    }

    /** 课程审计: 汇总每门课的视频任务点完成情况, "还差什么" */
    public static String audit(Context ctx){
        try{
            java.util.List<Course> cs=listCourses(ctx);
            StringBuilder sb=new StringBuilder();
            for(Course c:cs){
                java.util.List<VideoJob> vs=listVideoJobs(ctx, c);
                if(vs.isEmpty()) continue;
                sb.append("· ").append(c.name).append(" 视频 ").append(vs.size()).append(" 个待确认\n");
            }
            if(sb.length()==0) return "没拿到课程 (需学通已登录, 或该账号无视频任务点)";
            return sb.toString();
        }catch(Throwable t){ return "审计失败: "+t; }
    }

    /** 刷课驱动: 对指定课程的视频任务点逐个上报心跳到末尾 (后台线程跑, 带节奏)。默认 autoVideo=false 时不会调用。 */
    public static String run(Context ctx, KsnAgnes.Cfg cfg, Course target){
        String uid="";
        try{
            KsnAgnes.Cfg c=cfg==null?KsnAgnes.load(ctx):cfg;
            java.util.List<VideoJob> jobs=listVideoJobs(ctx, target);
            if(jobs.isEmpty()) return "该课程没识别到视频任务点";
            int speed=c.videoSpeed>0?(int)(c.videoSpeed):1;
            int sleepMs=3000/speed;   // 节奏, 防 秒 上 报 被 风 控
            StringBuilder done=new StringBuilder();
            for(VideoJob j:jobs){
                VStatus st=videoStatus(ctx, j.objectId, "0");
                int dur=st!=null?st.duration:0; if(dur<=0) dur=600;   // 缺 状态 给 10min 兜 底
                int pt=0; boolean passed=false;
                for(int k=0;k<60;k++){
                    pt=(int)(Math.min(dur, pt + sleepMs/1000.0*speed));
                    passed=reportVideo(ctx, target, j, uid, pt, dur, k==0?4:3);
                    if(passed) break;
                    if(pt>=dur){ Thread.sleep(2000); continue; }   // 末尾 等 服 务 端 确 认
                    Thread.sleep(sleepMs);
                }
                done.append(jo_name(j)).append(passed?" ✓":" ✗(需本人)\n");
            }
            return done.length()>0?done.toString():"无";
        }catch(Throwable t){ Log.i(TAG,"run err "+t); return "刷课中断: "+t; }
    }
    private static String jo_name(VideoJob j){ return j.name.length()>0?j.name:("视频"+j.objectId); }
    private static String encode(String s){ try{ return java.net.URLEncoder.encode(s==null?"":s,"UTF-8"); }catch(Throwable t){ return ""; } }
}
