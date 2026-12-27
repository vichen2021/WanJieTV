package com.pilipala.wjcms;

import java.io.*;
import java.net.*;
import java.security.Principal;
import java.security.cert.Certificate;
import java.util.*;
import java.util.concurrent.*;
import javax.net.ssl.HttpsURLConnection;
import org.json.JSONObject;

/** 在内存中执行真实客户端与会话生命周期，不发送 HTTP 请求 */
public final class MobileAutomaticAccountChecks {
    static int passed;
    static final String KEY = "android-mobile_account_setup";
    static final String PENDING = "xhabcdefghij:" + new String(new char[64]).replace('\0', 'a');
    static void check(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
        System.out.println("PASS " + (++passed) + ": " + label);
    }
    static final class Memory implements CmsAccountSession.Store {
        final Map<String,String> values = new HashMap<>();
        String failKey = "";
        public String read(String k) { return values.getOrDefault(k, ""); }
        public boolean write(String k, String v) {
            if (k.equals(failKey) && !v.isEmpty()) return false;
            values.put(k,v); return true;
        }
    }
    static final class Api implements CmsAccountClient.ConnectionFactory {
        final Memory store;
        String name="", password="", member="member-fixture", profileMember="member-fixture";
        int registrations, logins, refreshes, profiles, guests, logouts, failLogin, failRefresh, failProfile;
        boolean passwordChanged;
        boolean lostResponse;
        String deviceType="";
        Api(Memory s) {store=s;}
        public HttpsURLConnection open(URL u) { return new Connection(u,this); }
        String reply(Connection c) throws IOException {
            try {
                String path=c.urlPath();
                JSONObject body=c.output.size()==0 ? new JSONObject() : new JSONObject(c.output.toString("UTF-8"));
                if (path.endsWith("/register") || path.endsWith("/login")) {
                    String enteredName=body.getString("memberName"), enteredPassword=body.getString("password");
                    deviceType=body.optString("deviceType");
                    if (path.endsWith("/register")) {
                        registrations++;
                        if (store.read(KEY).isEmpty()) throw new AssertionError("registration attempted before saved setup");
                        if (!name.isEmpty()) {c.status=400;return "{}";}
                        name=enteredName; password=enteredPassword;
                        if (lostResponse) {lostResponse=false;throw new SocketTimeoutException("fixture response lost");}
                    } else {
                        logins++;
                        if (failLogin!=0) {c.status=failLogin;return "{}";}
                        if (!name.equals(enteredName) || !password.equals(enteredPassword)) {c.status=400;return "{}";}
                    }
                    return credentials();
                }
                if (path.endsWith("/refresh-token")) {
                    refreshes++;
                    if (failRefresh!=0) {c.status=failRefresh;return "{}";}
                    if (c.getRequestProperty("Authorization")!=null) throw new AssertionError("refresh used Bearer");
                    return credentials();
                }
                if (path.endsWith("/info")) {
                    profiles++;
                    if (failProfile!=0) {c.status=failProfile;return "{}";}
                    if (!"Bearer fixture-access".equals(c.getRequestProperty("Authorization")))
                        throw new AssertionError("profile missing authenticated token");
                    return new JSONObject().put("id",profileMember).put("nick",name.isEmpty()?"离线验收账号":name).toString();
                }
                if (path.endsWith("/change-password")) {
                    if (!password.equals(body.getString("oldPassword"))) throw new AssertionError("wrong old password");
                    password=body.getString("newPassword");passwordChanged=true;c.status=204;return "";
                }
                if (path.endsWith("/device-register")) {guests++;return credentials();}
                if (path.endsWith("/logout")) {logouts++;c.status=204;return "";}
                throw new AssertionError("unexpected endpoint");
            } catch (org.json.JSONException e) {throw new IOException(e);}
        }
        String credentials() throws org.json.JSONException {
            return new JSONObject().put("memberId",member).put("token","fixture-access").put("refreshToken","fixture-refresh").toString();
        }
    }
    static final class Connection extends HttpsURLConnection {
        final Api api;
        final ByteArrayOutputStream output=new ByteArrayOutputStream();
        int status=200;
        String response;
        Connection(URL u, Api a) {super(u);api=a;}
        String urlPath(){return url.getPath();}
        public OutputStream getOutputStream(){return output;}
        public int getResponseCode() throws IOException {if(response==null)response=api.reply(this);return status;}
        public InputStream getInputStream() throws IOException {return new ByteArrayInputStream(response.getBytes("UTF-8"));}
        public void disconnect(){} public boolean usingProxy(){return false;} public void connect(){}
        public String getCipherSuite(){return "fixture";}
        public Certificate[] getLocalCertificates(){return null;} public Certificate[] getServerCertificates(){return null;}
        public Principal getPeerPrincipal(){return null;} public Principal getLocalPrincipal(){return null;}
    }
    static CmsAccountSession session(Api api, boolean automatic) {
        return new CmsAccountSession(new CmsAccountClient("https://fixture.invalid",api,null,null),api.store,"android-mobile",automatic);
    }
    interface Action { void run() throws Exception; }
    static void fails(Action action, String label) throws Exception {
        boolean failed=false;
        try {action.run();} catch(IOException expected) {failed=true;}
        check(failed,label);
    }
    static void drain() throws Exception {
        CountDownLatch latch=new CountDownLatch(1);
        CmsAccountSession.enqueue(latch::countDown);
        if(!latch.await(5,TimeUnit.SECONDS))throw new AssertionError("worker timeout");
    }
    public static void main(String[] args) throws Exception {
        Memory store=new Memory();Api api=new Api(store);CmsAccountSession first=session(api,true);
        first.restoreOrRegister();
        check(api.registrations==1 && first.verifiedMemberId().equals(api.member),"首次自动注册并验证会员身份");
        check(api.name.matches("xh[a-z0-9]{10}") && api.password.matches("[a-f0-9]{64}") && "android-mobile".equals(api.deviceType),"账号格式及手机发行身份符合服务端契约");
        check("complete".equals(store.read(KEY)) && store.read("refresh").contains("generated") && first.hasGeneratedCredentials(),"成功后恢复凭据与刷新会话同存一条加密记录");
        CmsAccountSession restored=session(api,true);restored.restoreOrRegister();
        check(api.registrations==1 && api.logins==0 && api.refreshes==1 && api.member.equals(restored.verifiedMemberId()),"新进程通过刷新会话自动登录原账号");
        check(restored.logout().localErased && session(api,true).restoreOrRegister()==null && api.registrations==1,"主动退出后不自动登录或再建账号");

        Memory pending=new Memory();Api dropped=new Api(pending);dropped.lostResponse=true;
        fails(()->session(dropped,true).restoreOrRegister(),"注册响应丢失时保留恢复记录");
        String recovery=pending.read(KEY);
        session(dropped,true).restoreOrRegister();
        check(dropped.registrations==1 && dropped.logins==1 && recovery.startsWith(dropped.name+":"),"重启使用同一账号登录，不重复注册");

        Memory before=new Memory();before.write(KEY,PENDING);Api notSent=new Api(before);
        session(notSent,true).restoreOrRegister();
        check(notSent.logins==1 && notSent.registrations==1 && PENDING.startsWith(notSent.name+":"),"请求前中断后先登录，账号未创建才使用原记录注册");

        Memory transientStore=new Memory();transientStore.write(KEY,PENDING);Api unavailable=new Api(transientStore);unavailable.failLogin=503;
        fails(()->session(unavailable,true).restoreOrRegister(),"临时服务失败保持可重试状态");
        check(unavailable.registrations==0 && PENDING.equals(transientStore.read(KEY)),"服务失败不会触发新账号注册");

        Memory deniedStore=new Memory();deniedStore.write(KEY,PENDING);Api denied=new Api(deniedStore);denied.failLogin=403;
        fails(()->session(denied,true).restoreOrRegister(),"权限拒绝不会绕过为注册");
        check(denied.registrations==0,"403 不触发注册请求");

        Memory disk=new Memory();disk.failKey=KEY;Api diskApi=new Api(disk);
        fails(()->session(diskApi,true).restoreOrRegister(),"待注册记录不能落盘时中止");
        check(diskApi.registrations==0,"存储失败不创建无法恢复的账号");

        Memory refreshDisk=new Memory();refreshDisk.failKey="refresh";Api diskRefreshApi=new Api(refreshDisk);
        fails(()->session(diskRefreshApi,true).restoreOrRegister(),"刷新会话保存失败不确认注册完成");
        check(refreshDisk.read(KEY).startsWith("xh"),"会话写入失败仍保留同账号恢复记录");
        refreshDisk.failKey="";session(diskRefreshApi,true).restoreOrRegister();
        check(diskRefreshApi.registrations==1 && diskRefreshApi.logins==1,"存储恢复后继续登录原账号");

        Memory owner=new Memory();Api wrong=new Api(owner);wrong.profileMember="different-member";
        CmsAccountSession mismatch=session(wrong,true);
        fails(()->mismatch.restoreOrRegister(),"资料归属不一致时拒绝接受会话");
        check(!mismatch.hasSession() && mismatch.verifiedMemberId().isEmpty(),"错误归属不开放会员功能");

        Memory expired=new Memory();Api exp=new Api(expired);session(exp,true).restoreOrRegister();exp.failRefresh=401;
        CmsAccountSession renewed=session(exp,true);renewed.restoreOrRegister();
        check(exp.logins==1 && exp.registrations==1 && renewed.verifiedMemberId().equals(exp.member),"刷新过期后自动登录原账号，不重新注册");
        exp.failLogin=401;
        CmsAccountSession revoked=session(exp,true);
        fails(()->revoked.restoreOrRegister(),"已撤销刷新凭据要求重新登录");
        check(revoked.restoreOrRegister()==null && exp.registrations==1,"会话失效不以自动新建账号替代");

        Memory old=new Memory();Api legacy=new Api(old);old.write(KEY,PENDING);session(legacy,true).restoreOrRegister();old.values.remove(KEY);
        session(legacy,true).restoreOrRegister();
        check(legacy.registrations==1 && legacy.refreshes==1,"升级后已有登录会话优先恢复，不替换会员");

        Memory secret=new Memory();Api secretApi=new Api(secret);CmsAccountSession changing=session(secretApi,true);
        changing.restoreOrRegister();String username=changing.accountName();changing.changePassword("", "fixture-new-password");
        check(secretApi.passwordChanged && !changing.hasSession() && !changing.hasGeneratedCredentials(),"自动账号设置密码后清除旧会话及自动凭据");
        changing.authenticate(false,username,"fixture-new-password","");
        check(changing.verifiedMemberId().equals(secretApi.member) && !changing.hasGeneratedCredentials(),"设置的用户名密码可手动登录同一账号");

        Memory verify=new Memory();verify.write(KEY,PENDING);Api forbiddenProfile=new Api(verify);
        forbiddenProfile.name=PENDING.substring(0,12);forbiddenProfile.password=PENDING.substring(13);forbiddenProfile.failProfile=401;
        fails(()->session(forbiddenProfile,true).restoreOrRegister(),"登录后资料认证失败保留原账号");
        check(forbiddenProfile.registrations==0,"资料失败不会误触发注册");

        Memory privacy=new Memory();Api privacyApi=new Api(privacy);session(privacyApi,true).start(true);drain();
        check(privacyApi.registrations==0 && privacy.values.isEmpty(),"隐私模式不注册且不写入账号状态");
        Memory generic=new Memory();Api genericApi=new Api(generic);CmsAccountSession genericSession=session(genericApi,false);genericSession.start(false);drain();
        check(genericApi.guests==1 && genericApi.registrations==0 && !genericSession.hasSession(),"未启用自动注册的原调用方保留既有行为");
        System.out.println("PASS: "+passed+" automatic account assertions (in-memory, no HTTP)");
        System.exit(0);
    }
}
