package com.toupingbox.receiver.core;

import com.toupingbox.receiver.core.HttpServer.Request;
import com.toupingbox.receiver.core.HttpServer.Response;

import java.io.OutputStream;
import java.net.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.*;

/** DLNA MediaRenderer：设备描述、SOAP 控制、事件订阅。 */
public final class Dlna {
    static final String DEVICE = "urn:schemas-upnp-org:device:MediaRenderer:1";
    static final String AVT = "urn:schemas-upnp-org:service:AVTransport:1";
    static final String RC = "urn:schemas-upnp-org:service:RenderingControl:1";
    static final String CM = "urn:schemas-upnp-org:service:ConnectionManager:1";
    private static final String XML = "text/xml; charset=\"utf-8\"";
    private static final String HEAD = "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n";

    private static final String SINK;
    static {
        StringBuilder b = new StringBuilder();
        for (String m : ("video/mp4,video/mpeg,video/x-matroska,video/x-msvideo,video/avi,video/quicktime,video/x-flv,video/flv,"
                + "video/webm,video/3gpp,video/x-ms-wmv,video/mp2t,video/vnd.dlna.mpeg-tts,video/MP2T,video/m3u8,video/*,"
                + "application/vnd.apple.mpegurl,application/x-mpegURL,application/dash+xml,application/octet-stream,"
                + "audio/mpeg,audio/mp4,audio/aac,audio/x-m4a,audio/flac,audio/x-flac,audio/wav,audio/x-wav,audio/ogg,audio/L16,"
                + "audio/x-ms-wma,audio/*,image/jpeg,image/png,image/gif,image/webp,image/*").split(","))
            b.append(b.length() == 0 ? "" : ",").append("http-get:*:").append(m).append(":*");
        SINK = b.toString();
    }

    // 动作|参数（< 输入，> 输出）=关联变量
    private static final String AVT_DEF = "SetAVTransportURI|<CurrentURI=AVTransportURI,<CurrentURIMetaData=AVTransportURIMetaData\n"
            + "SetNextAVTransportURI|<NextURI=NextAVTransportURI,<NextURIMetaData=NextAVTransportURIMetaData\n"
            + "GetMediaInfo|>NrTracks=NumberOfTracks,>MediaDuration=CurrentMediaDuration,>CurrentURI=AVTransportURI,>CurrentURIMetaData=AVTransportURIMetaData,>NextURI=NextAVTransportURI,>NextURIMetaData=NextAVTransportURIMetaData,>PlayMedium=PlaybackStorageMedium,>RecordMedium=RecordStorageMedium,>WriteStatus=RecordMediumWriteStatus\n"
            + "GetTransportInfo|>CurrentTransportState=TransportState,>CurrentTransportStatus=TransportStatus,>CurrentSpeed=TransportPlaySpeed\n"
            + "GetPositionInfo|>Track=CurrentTrack,>TrackDuration=CurrentTrackDuration,>TrackMetaData=CurrentTrackMetaData,>TrackURI=CurrentTrackURI,>RelTime=RelativeTimePosition,>AbsTime=AbsoluteTimePosition,>RelCount=RelativeCounterPosition,>AbsCount=AbsoluteCounterPosition\n"
            + "GetDeviceCapabilities|>PlayMedia=PossiblePlaybackStorageMedia,>RecMedia=PossibleRecordStorageMedia,>RecQualityModes=PossibleRecordQualityModes\n"
            + "GetTransportSettings|>PlayMode=CurrentPlayMode,>RecQualityMode=CurrentRecordQualityMode\n"
            + "GetCurrentTransportActions|>Actions=CurrentTransportActions\n"
            + "Stop|\nPlay|<Speed=TransportPlaySpeed\nPause|\nSeek|<Unit=A_ARG_TYPE_SeekMode,<Target=A_ARG_TYPE_SeekTarget\nNext|\nPrevious|\n"
            + "SetPlayMode|<NewPlayMode=CurrentPlayMode";
    private static final String RC_DEF = "ListPresets|>CurrentPresetNameList=PresetNameList\nSelectPreset|<PresetName=A_ARG_TYPE_PresetName\n"
            + "GetMute|<Channel=A_ARG_TYPE_Channel,>CurrentMute=Mute\nSetMute|<Channel=A_ARG_TYPE_Channel,<DesiredMute=Mute\n"
            + "GetVolume|<Channel=A_ARG_TYPE_Channel,>CurrentVolume=Volume\nSetVolume|<Channel=A_ARG_TYPE_Channel,<DesiredVolume=Volume";
    private static final String CM_DEF = "GetProtocolInfo|>Source=SourceProtocolInfo,>Sink=SinkProtocolInfo\n"
            + "GetCurrentConnectionIDs|>ConnectionIDs=CurrentConnectionIDs\n"
            + "GetCurrentConnectionInfo|<ConnectionID=A_ARG_TYPE_ConnectionID,>RcsID=A_ARG_TYPE_RcsID,>AVTransportID=A_ARG_TYPE_AVTransportID,>ProtocolInfo=A_ARG_TYPE_ProtocolInfo,>PeerConnectionManager=A_ARG_TYPE_ConnectionManager,>PeerConnectionID=A_ARG_TYPE_ConnectionID,>Direction=A_ARG_TYPE_Direction,>Status=A_ARG_TYPE_ConnectionStatus";

    private static final Map<String, String> ALLOWED = new HashMap<>();
    static {
        ALLOWED.put("TransportState", "STOPPED,PLAYING,PAUSED_PLAYBACK,TRANSITIONING,NO_MEDIA_PRESENT");
        ALLOWED.put("TransportStatus", "OK,ERROR_OCCURRED");
        ALLOWED.put("CurrentPlayMode", "NORMAL");
        ALLOWED.put("TransportPlaySpeed", "1");
        ALLOWED.put("A_ARG_TYPE_SeekMode", "REL_TIME,ABS_TIME,TRACK_NR");
        ALLOWED.put("A_ARG_TYPE_Channel", "Master");
        ALLOWED.put("A_ARG_TYPE_PresetName", "FactoryDefaults");
        ALLOWED.put("A_ARG_TYPE_Direction", "Input,Output");
        ALLOWED.put("A_ARG_TYPE_ConnectionStatus", "OK,ContentFormatMismatch,InsufficientBandwidth,UnreliableChannel,Unknown");
    }

    private static final class Sub { String sid, service; URL url; int seq; volatile long expires; }

    private final Renderer player;
    private final String udn;
    private volatile String name;
    private final Map<String, Sub> subs = new ConcurrentHashMap<>();
    private final Map<String, String> scpd = new HashMap<>();
    private volatile boolean running = true;

    public Dlna(Renderer player, String udn, String name) {
        this.player = player;
        this.udn = udn;
        this.name = name;
        scpd.put("avt", scpd(AVT_DEF, true));
        scpd.put("rc", scpd(RC_DEF, true));
        scpd.put("cm", scpd(CM_DEF, false));
    }

    public void setName(String n) { name = n; }

    public void start() {
        Thread t = new Thread(new Runnable() { public void run() { eventLoop(); } }, "gena");
        t.setDaemon(true);
        t.start();
    }

    public void stop() { running = false; }

    /** 不属于 DLNA 的路径返回 null。 */
    public Response handle(Request r) throws Exception {
        if (r.path.equals("/description.xml")) return Response.text(200, XML, description());
        if (!r.path.startsWith("/upnp/")) return null;
        String[] p = r.path.split("/");
        if (p.length < 4 || !scpd.containsKey(p[2])) return null;
        switch (p[3]) {
            case "scpd.xml": return Response.text(200, XML, scpd.get(p[2]));
            case "control": return control(p[2], r);
            case "event": return event(p[2], r);
        }
        return null;
    }

    private String description() {
        StringBuilder b = new StringBuilder(HEAD + "<root xmlns=\"urn:schemas-upnp-org:device-1-0\" xmlns:dlna=\"urn:schemas-dlna-org:device-1-0\">"
                + "<specVersion><major>1</major><minor>0</minor></specVersion><device><deviceType>" + DEVICE + "</deviceType>"
                + "<friendlyName>" + Xml.esc(name) + "</friendlyName><manufacturer>TouPingBox</manufacturer>"
                + "<modelDescription>DLNA Media Renderer</modelDescription><modelName>TouPingBox</modelName><modelNumber>1.0</modelNumber>"
                + "<UDN>" + udn + "</UDN><dlna:X_DLNADOC>DMR-1.50</dlna:X_DLNADOC><iconList><icon><mimetype>image/png</mimetype>"
                + "<width>96</width><height>96</height><depth>32</depth><url>/icon.png</url></icon></iconList><serviceList>");
        String[][] s = {{AVT, "AVTransport", "avt"}, {RC, "RenderingControl", "rc"}, {CM, "ConnectionManager", "cm"}};
        for (String[] x : s)
            b.append("<service><serviceType>").append(x[0]).append("</serviceType><serviceId>urn:upnp-org:serviceId:").append(x[1])
                    .append("</serviceId><SCPDURL>/upnp/").append(x[2]).append("/scpd.xml</SCPDURL><controlURL>/upnp/").append(x[2])
                    .append("/control</controlURL><eventSubURL>/upnp/").append(x[2]).append("/event</eventSubURL></service>");
        return b.append("</serviceList></device></root>").toString();
    }

    private static String scpd(String def, boolean instance) {
        StringBuilder a = new StringBuilder();
        Set<String> vars = new LinkedHashSet<>();
        for (String line : def.split("\n")) {
            String[] x = line.split("\\|", 2);
            a.append("<action><name>").append(x[0]).append("</name><argumentList>");
            for (String arg : ((instance ? "<InstanceID=A_ARG_TYPE_InstanceID," : "") + x[1]).split(",")) {
                if (arg.isEmpty()) continue;
                int e = arg.indexOf('=');
                String v = arg.substring(e + 1);
                vars.add(v);
                a.append("<argument><name>").append(arg, 1, e).append("</name><direction>").append(arg.charAt(0) == '<' ? "in" : "out")
                        .append("</direction><relatedStateVariable>").append(v).append("</relatedStateVariable></argument>");
            }
            a.append("</argumentList></action>");
        }
        StringBuilder t = new StringBuilder();
        if (instance) vars.add("LastChange");
        for (String v : vars) {
            String type = v.equals("Mute") ? "boolean" : v.equals("Volume") ? "ui2"
                    : v.equals("A_ARG_TYPE_InstanceID") || v.equals("CurrentTrack") || v.equals("NumberOfTracks") ? "ui4"
                    : v.endsWith("CounterPosition") || v.equals("A_ARG_TYPE_ConnectionID") || v.equals("A_ARG_TYPE_RcsID")
                    || v.equals("A_ARG_TYPE_AVTransportID") ? "i4" : "string";
            boolean ev = v.equals("LastChange") || v.equals("SinkProtocolInfo") || v.equals("SourceProtocolInfo") || v.equals("CurrentConnectionIDs");
            t.append("<stateVariable sendEvents=\"").append(ev ? "yes" : "no").append("\"><name>").append(v).append("</name><dataType>")
                    .append(type).append("</dataType>");
            if (ALLOWED.containsKey(v)) {
                t.append("<allowedValueList>");
                for (String o : ALLOWED.get(v).split(",")) t.append("<allowedValue>").append(o).append("</allowedValue>");
                t.append("</allowedValueList>");
            }
            if (v.equals("Volume")) t.append("<allowedValueRange><minimum>0</minimum><maximum>100</maximum><step>1</step></allowedValueRange>");
            t.append("</stateVariable>");
        }
        return HEAD + "<scpd xmlns=\"urn:schemas-upnp-org:service-1-0\"><specVersion><major>1</major><minor>0</minor></specVersion><actionList>"
                + a + "</actionList><serviceStateTable>" + t + "</serviceStateTable></scpd>";
    }

    // ---------- SOAP ----------

    private static final class UpnpError extends Exception {
        final int code;
        UpnpError(int c, String m) { super(m); code = c; }
    }

    private Response control(String svc, Request r) throws Exception {
        String body = r.text(), sa = r.header("soapaction"), action = null;
        if (sa != null && sa.contains("#")) action = sa.substring(sa.indexOf('#') + 1).replace("\"", "").trim();
        if (action == null) {
            Matcher m = Pattern.compile("Body[^>]*>\\s*<(?:[\\w.-]+:)?(\\w+)").matcher(body);
            if (m.find()) action = m.group(1);
        }
        String urn = svc.equals("avt") ? AVT : svc.equals("rc") ? RC : CM;
        try {
            StringBuilder b = new StringBuilder(HEAD + "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body><u:"
                    + action + "Response xmlns:u=\"" + urn + "\">");
            String[] out = svc.equals("avt") ? avt(action, body) : svc.equals("rc") ? rc(action, body) : cm(action);
            for (int i = 0; i < out.length; i += 2)
                b.append('<').append(out[i]).append('>').append(Xml.esc(out[i + 1])).append("</").append(out[i]).append('>');
            return Response.text(200, XML, b + "</u:" + action + "Response></s:Body></s:Envelope>").with("EXT", "");
        } catch (UpnpError e) {
            return Response.text(500, XML, HEAD + "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body><s:Fault><faultcode>s:Client</faultcode><faultstring>UPnPError</faultstring><detail><UPnPError xmlns=\"urn:schemas-upnp-org:control-1-0\"><errorCode>"
                    + e.code + "</errorCode><errorDescription>" + e.getMessage() + "</errorDescription></UPnPError></detail></s:Fault></s:Body></s:Envelope>");
        }
    }

    private static final String[] NONE = {};

    private String[] avt(String a, String body) throws UpnpError {
        switch (String.valueOf(a)) {
            case "SetAVTransportURI": {
                String uri = Xml.tag(body, "CurrentURI"), meta = Xml.tag(body, "CurrentURIMetaData");
                if (uri == null || uri.isEmpty()) { player.stop(); return NONE; }
                if (!uri.matches("(?i)https?://.*")) throw new UpnpError(716, "Resource not found");
                String mime = null;
                if (meta != null) {
                    Matcher m = Pattern.compile("protocolInfo\\s*=\\s*[\"'][^:\"']*:[^:\"']*:([^:\"']+)").matcher(meta);
                    if (m.find()) mime = m.group(1);
                    if (mime == null || mime.contains("*")) {
                        String c = Xml.tag(meta, "class");
                        if (c != null && c.contains("imageItem")) mime = "image/*";
                    }
                }
                String title = Xml.tag(meta, "title");
                player.setUri(uri, title == null ? "" : title, mime == null ? "" : mime, meta == null ? "" : meta);
                return NONE;
            }
            case "Play": if (player.uri().isEmpty()) throw new UpnpError(701, "Transition not available"); player.play(); return NONE;
            case "Pause": player.pause(); return NONE;
            case "Stop": player.stop(); return NONE;
            case "Seek": {
                String u = Xml.tag(body, "Unit"), t = Xml.tag(body, "Target");
                if (u != null && u.endsWith("_TIME")) {
                    try { player.seek(Xml.parseTime(t)); } catch (RuntimeException e) { throw new UpnpError(711, "Illegal seek target"); }
                } else if (!"TRACK_NR".equals(u)) throw new UpnpError(710, "Seek mode not supported");
                return NONE;
            }
            case "GetTransportInfo":
                return new String[]{"CurrentTransportState", player.state(), "CurrentTransportStatus",
                        player.error().isEmpty() ? "OK" : "ERROR_OCCURRED", "CurrentSpeed", "1"};
            case "GetPositionInfo": {
                String pos = Xml.time(player.position());
                return new String[]{"Track", player.uri().isEmpty() ? "0" : "1", "TrackDuration", Xml.time(player.duration()),
                        "TrackMetaData", player.metadata(), "TrackURI", player.uri(), "RelTime", pos, "AbsTime", pos,
                        "RelCount", "2147483647", "AbsCount", "2147483647"};
            }
            case "GetMediaInfo":
                return new String[]{"NrTracks", player.uri().isEmpty() ? "0" : "1", "MediaDuration", Xml.time(player.duration()),
                        "CurrentURI", player.uri(), "CurrentURIMetaData", player.metadata(), "NextURI", "", "NextURIMetaData", "",
                        "PlayMedium", "NETWORK", "RecordMedium", "NOT_IMPLEMENTED", "WriteStatus", "NOT_IMPLEMENTED"};
            case "GetDeviceCapabilities":
                return new String[]{"PlayMedia", "NETWORK", "RecMedia", "NOT_IMPLEMENTED", "RecQualityModes", "NOT_IMPLEMENTED"};
            case "GetTransportSettings": return new String[]{"PlayMode", "NORMAL", "RecQualityMode", "NOT_IMPLEMENTED"};
            case "GetCurrentTransportActions": return new String[]{"Actions", "Play,Pause,Stop,Seek"};
            case "SetPlayMode": return NONE;
            case "SetNextAVTransportURI": throw new UpnpError(602, "Optional action not implemented");
            case "Next": case "Previous": throw new UpnpError(711, "Illegal seek target");
        }
        throw new UpnpError(401, "Invalid action");
    }

    private String[] rc(String a, String body) throws UpnpError {
        switch (String.valueOf(a)) {
            case "GetVolume": return new String[]{"CurrentVolume", "" + player.volume()};
            case "SetVolume":
                try { player.setVolume(Math.max(0, Math.min(100, Integer.parseInt(Xml.tag(body, "DesiredVolume").trim())))); }
                catch (RuntimeException e) { throw new UpnpError(402, "Invalid args"); }
                return NONE;
            case "GetMute": return new String[]{"CurrentMute", player.muted() ? "1" : "0"};
            case "SetMute": {
                String v = Xml.tag(body, "DesiredMute");
                player.setMuted("1".equals(v) || "true".equalsIgnoreCase(v) || "yes".equalsIgnoreCase(v));
                return NONE;
            }
            case "ListPresets": return new String[]{"CurrentPresetNameList", "FactoryDefaults"};
            case "SelectPreset": return NONE;
        }
        throw new UpnpError(401, "Invalid action");
    }

    private String[] cm(String a) throws UpnpError {
        switch (String.valueOf(a)) {
            case "GetProtocolInfo": return new String[]{"Source", "", "Sink", SINK};
            case "GetCurrentConnectionIDs": return new String[]{"ConnectionIDs", "0"};
            case "GetCurrentConnectionInfo":
                return new String[]{"RcsID", "0", "AVTransportID", "0", "ProtocolInfo", "", "PeerConnectionManager", "",
                        "PeerConnectionID", "-1", "Direction", "Input", "Status", "OK"};
        }
        throw new UpnpError(401, "Invalid action");
    }

    // ---------- 事件订阅 ----------

    private Response event(String svc, Request r) throws Exception {
        String sid = r.header("sid");
        if (r.method.equals("UNSUBSCRIBE")) {
            return sid != null && subs.remove(sid) != null ? new Response(200, null, new byte[0]) : new Response(412, null, new byte[0]);
        }
        if (!r.method.equals("SUBSCRIBE")) return new Response(405, null, new byte[0]);
        int sec = 1800;
        String to = r.header("timeout");
        if (to != null && to.toLowerCase(Locale.US).matches("second-\\d{1,6}")) sec = Math.max(60, Math.min(1800, Integer.parseInt(to.substring(7))));
        final Sub s;
        if (sid != null) {
            s = subs.get(sid);
            if (s == null) return new Response(412, null, new byte[0]);
        } else {
            String cb = r.header("callback");
            Matcher m = Pattern.compile("<(http://[^>]+)>").matcher(cb == null ? "" : cb);
            s = new Sub();
            // 只向订阅者自己的地址发事件
            while (m.find() && s.url == null) {
                URL u = new URL(m.group(1));
                if (InetAddress.getByName(u.getHost()).equals(r.peer)) s.url = u;
            }
            if (s.url == null || subs.size() >= 50) return new Response(412, null, new byte[0]);
            s.sid = "uuid:" + UUID.randomUUID();
            s.service = svc;
        }
        s.expires = System.currentTimeMillis() + sec * 1000L;
        Response res = new Response(200, null, new byte[0]).with("SID", s.sid).with("TIMEOUT", "Second-" + sec);
        if (sid == null) res.after = new Runnable() { public void run() {
            Ssdp.sleep(50);
            send(s, snapshot(s.service));
            subs.put(s.sid, s);
        } };
        return res;
    }

    private String snapshot(String svc) {
        if (svc.equals("cm")) return "<e:property><SourceProtocolInfo></SourceProtocolInfo></e:property><e:property><SinkProtocolInfo>"
                + Xml.esc(SINK) + "</SinkProtocolInfo></e:property><e:property><CurrentConnectionIDs>0</CurrentConnectionIDs></e:property>";
        String v;
        if (svc.equals("avt")) {
            String d = Xml.time(player.duration());
            v = "<Event xmlns=\"urn:schemas-upnp-org:metadata-1-0/AVT/\"><InstanceID val=\"0\"><TransportState val=\"" + player.state()
                    + "\"/><TransportStatus val=\"" + (player.error().isEmpty() ? "OK" : "ERROR_OCCURRED") + "\"/><AVTransportURI val=\""
                    + Xml.esc(player.uri()) + "\"/><CurrentTrackURI val=\"" + Xml.esc(player.uri()) + "\"/><CurrentTrackDuration val=\"" + d
                    + "\"/><CurrentMediaDuration val=\"" + d + "\"/><CurrentTransportActions val=\"Play,Pause,Stop,Seek\"/></InstanceID></Event>";
        } else {
            v = "<Event xmlns=\"urn:schemas-upnp-org:metadata-1-0/RCS/\"><InstanceID val=\"0\"><Volume channel=\"Master\" val=\"" + player.volume()
                    + "\"/><Mute channel=\"Master\" val=\"" + (player.muted() ? 1 : 0) + "\"/></InstanceID></Event>";
        }
        return "<e:property><LastChange>" + Xml.esc(v) + "</LastChange></e:property>";
    }

    private void eventLoop() {
        String a = "", b = "";
        while (running) {
            String na = snapshot("avt"), nb = snapshot("rc");
            long now = System.currentTimeMillis();
            for (Sub s : subs.values()) {
                if (s.expires < now) subs.remove(s.sid);
                else if (s.service.equals("avt") && !na.equals(a)) send(s, na);
                else if (s.service.equals("rc") && !nb.equals(b)) send(s, nb);
            }
            a = na;
            b = nb;
            Ssdp.sleep(300);
        }
    }

    private void send(Sub s, String props) {
        try (Socket c = new Socket()) {
            byte[] body = (HEAD + "<e:propertyset xmlns:e=\"urn:schemas-upnp-org:event-1-0\">" + props + "</e:propertyset>").getBytes("UTF-8");
            int port = s.url.getPort() < 0 ? 80 : s.url.getPort();
            c.connect(new InetSocketAddress(s.url.getHost(), port), 1500);
            c.setSoTimeout(1500);
            OutputStream o = c.getOutputStream();
            String f = s.url.getFile();
            o.write(("NOTIFY " + (f.isEmpty() ? "/" : f) + " HTTP/1.1\r\nHOST: " + s.url.getHost() + ":" + port
                    + "\r\nCONTENT-TYPE: text/xml; charset=\"utf-8\"\r\nNT: upnp:event\r\nNTS: upnp:propchange\r\nSID: " + s.sid
                    + "\r\nSEQ: " + s.seq + "\r\nCONTENT-LENGTH: " + body.length + "\r\nConnection: close\r\n\r\n").getBytes("UTF-8"));
            o.write(body);
            o.flush();
            c.getInputStream().read();
            s.seq++;
        } catch (Exception e) {
            if (e instanceof ConnectException) subs.remove(s.sid);   // 手机端已退出
        }
    }
}
