package com.extra.han.astradrives;

import java.io.*;
import java.net.*;
import java.util.*;
import org.codelibs.jcifs.smb.CIFSContext;
import org.codelibs.jcifs.smb.SmbConstants;
import org.codelibs.jcifs.smb.config.PropertyConfiguration;
import org.codelibs.jcifs.smb.context.BaseContext;
import org.codelibs.jcifs.smb.impl.*;

/** One isolated transport pool per discovery target or open place. No process-wide credentials. */
public final class SmbShare implements AutoCloseable {
    private final BaseContext base;
    private final CIFSContext session;
    private final String server;
    private final String root;
    final boolean writable;
    private volatile boolean closed;
    private final boolean legacy;
    private final Map<String,Info> metadata = new LinkedHashMap<String,Info>(128,0.75f,true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String,Info> eldest) {return size()>4096;}
    };
    private long lastSpaceCheck;
    private long[] space = {0,0};

    public SmbShare(String host, String folder, String sourceIp, String username, String password,
                    boolean legacy, boolean writable) throws IOException {
        if (!SharePath.validHost(host)) throw new IllegalArgumentException("Invalid host");
        boolean guest = username == null;
        if (legacy && (!guest || writable)) throw new IllegalArgumentException("SMB 1 permits guest reading only");
        this.writable=writable;
        this.legacy=legacy;
        server="smb://"+host+"/";
        root=folder.isEmpty() ? null : server+new SharePath(host,folder).folder+"/";
        Properties p=new Properties();
        String prefix="jcifs.client.";
        p.setProperty("jcifs.resolveOrder","DNS");
        p.setProperty(prefix+"minVersion",legacy?"SMB1":"SMB202");
        p.setProperty(prefix+"maxVersion",legacy?"SMB1":"SMB311");
        p.setProperty(prefix+"useSMB2Negotiation",Boolean.toString(!legacy));
        p.setProperty(prefix+"ipcSigningEnforced",Boolean.toString(!guest));
        p.setProperty(prefix+"requireSecureNegotiate",Boolean.toString(!guest));
        p.setProperty(prefix+"signingEnforced",Boolean.toString(!guest));
        p.setProperty(prefix+"allowGuestFallback",Boolean.toString(guest));
        p.setProperty(prefix+"dfs.disabled","true");
        p.setProperty(prefix+"followSymlinks","false");
        p.setProperty(prefix+"preserveShareCase","true");
        p.setProperty(prefix+"maxRequestRetries","1");
        p.setProperty(prefix+"tcpNoDelay","true");
        p.setProperty(prefix+"connTimeout","3000");
        p.setProperty(prefix+"soTimeout","9000");
        p.setProperty(prefix+"responseTimeout","7000");
        p.setProperty(prefix+"sessionTimeout","20000");
        p.setProperty(prefix+"maxTransferSize","65536");
        p.setProperty(prefix+"attrExpirationPeriod","1800");
        if (sourceIp!=null) p.setProperty(prefix+"laddr",sourceIp);
        base=new BaseContext(new PropertyConfiguration(p));
        session=guest?base.withGuestCredentials():base.withCredentials(new NtlmPasswordAuthenticator("",username,password));
    }

    public List<String> shares() throws IOException {
        Set<String> names=new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        try(SmbFile directory = new SmbFile(server,session)) {
            for (SmbFile f:directory.listFiles()) try(SmbFile ignored=f) {
                String name=trimSlash(f.getName());
                if (f.getType()==SmbConstants.TYPE_SHARE && !name.endsWith("$") && SharePath.validName(name)) names.add(name);
            }
        }
        return new ArrayList<>(names);
    }
    private static String trimSlash(String s) {return s.endsWith("/")?s.substring(0,s.length()-1):s;}
    private SmbFile at(String path,boolean dir) throws IOException {
        if (closed || root==null) throw new IOException("Place closed");
        if (!path.isEmpty()) for(String item:path.split("/",-1)) SharePath.checkName(item);
        String address=root+path+(dir&&!path.isEmpty()?"/":"");
        SmbFile file=new SmbFile(address,session);
        // Do not allow the URL handler to reinterpret any part as an option or an alternate path.
        if (!file.getURL().getPath().equals(address.substring(server.length()-1)) ||
                file.getURL().getQuery()!=null || file.getURL().getUserInfo()!=null)
            throw new IOException("Unrepresentable file name");
        return file;
    }
    public void check() throws IOException {
        try(SmbFile d=at("",true); org.codelibs.jcifs.smb.SmbTreeHandle t=d.getTreeHandle()) {
            if (t.isSMB2()==legacy) throw new IOException("Unexpected SMB dialect");
            if (!d.exists()) throw new FileNotFoundException();
            if (!d.isDirectory()) throw new SmbException(NtStatus.NT_STATUS_NOT_A_DIRECTORY,null);
            // Opening the enumeration also checks List Folder access without fetching a whole tree.
            try (org.codelibs.jcifs.smb.CloseableIterator<org.codelibs.jcifs.smb.SmbResource> it=d.children()) { it.hasNext(); }
        }
    }

    static final class Info {
        final boolean dir,readOnly;
        final long size,time;
        final long stamp=System.nanoTime();
        Info(boolean dir,boolean readOnly,long size,long time) {
            this.dir=dir;this.readOnly=readOnly;this.size=size;this.time=time;
        }
    }
    private Info remember(String path,SmbFile f) throws IOException {
        int attr=f.getAttributes();
        if ((attr & 0x400)!=0) throw new FileNotFoundException(); // reparse point
        boolean dir=f.isDirectory();
        Info i=new Info(dir,!writable || (attr & SmbConstants.ATTR_READONLY)!=0,dir?0:f.length(),f.lastModified());
        metadata.put(path,i);
        return i;
    }
    Info stat(String path) throws IOException {
        if(path.isEmpty())return new Info(true,!writable,0,0);
        Info known=metadata.get(path);
        if(known!=null && System.nanoTime()-known.stamp<1_600_000_000L)return known;
        try(SmbFile f=at(path,false)) {
            if(!f.exists())throw new FileNotFoundException();
            return remember(path,f);
        }
    }
    Map<String,Info> list(String path) throws IOException {
        Map<String,Info> result=new LinkedHashMap<>();
        try(SmbFile d=at(path,true); org.codelibs.jcifs.smb.CloseableIterator<org.codelibs.jcifs.smb.SmbResource> it=d.children()) {
            while(it.hasNext()) {
                try(SmbFile f=(SmbFile)it.next()) {
                    String name=trimSlash(f.getName());
                    if(!SharePath.validName(name) || (f.getAttributes() & 0x400)!=0) continue;
                    if(result.size()>=50000)throw new IOException("Directory too large");
                    String child=path.isEmpty()?name:path+"/"+name;
                    result.put(name,remember(child,f));
                }
            }
        }
        return result;
    }
    void change(String path)throws IOException {
        if (!writable || path.isEmpty()) throw new SmbException(NtStatus.NT_STATUS_ACCESS_DENIED,null);
        metadata.remove(path);
    }
    void touch(String path,long millis)throws IOException {
        change(path);
        try(SmbFile f=at(path,false)){f.setLastModified(millis);}
    }
    void create(String path,boolean dir) throws IOException {
        change(path);
        try(SmbFile f=at(path,dir)){if(dir) f.mkdir(); else SingleEntry.create(f);}
    }
    void remove(String path,boolean dir) throws IOException {
        change(path);
        try(SmbFile f=at(path,dir)){SingleEntry.remove(f,dir);}
    }
    void move(String src,String dst,boolean replace) throws IOException {
        change(src); change(dst);
        try(SmbFile f=at(src,false); SmbFile to=at(dst,false)){f.renameTo(to,replace);}
        metadata.clear();
    }
    SmbRandomAccessFile open(String path,boolean write)throws IOException {
        if(write)change(path);
        if(stat(path).dir)throw new SmbException(NtStatus.NT_STATUS_FILE_IS_A_DIRECTORY,null);
        try(SmbFile f=at(path,false)){return f.openRandomAccess(write?"rw":"r");}
    }
    long[] space() {
        long now=System.nanoTime();
        if(lastSpaceCheck==0 || now-lastSpaceCheck>15_000_000_000L) {
            lastSpaceCheck=now;
            try(SmbFile d=at("",true)) {
                long available=Math.max(0,d.getDiskFreeSpace());
                space=new long[]{available,available};
                if(d.getType()==SmbConstants.TYPE_SHARE)space[0]=Math.max(available,d.length());
            } catch(IOException ignored) {}
        }
        return space;
    }
    @Override public void close() {
        closed=true;
        try{base.close();}catch(IOException ignored){}
    }

    // Never pass server-controlled exception text or login details to speech, logs or notifications.
    static int errno(Throwable error) {
        for(Throwable e=error;e!=null;e=e.getCause()) {
            if(e instanceof FileNotFoundException || e instanceof UnknownHostException) return 2;
            if(e instanceof SmbAuthException) return 13;
            if(e instanceof SocketTimeoutException)return 110;
            if(e instanceof SocketException)return 113;
            if(e instanceof IllegalArgumentException)return 22;
            if(e instanceof SmbException) switch(((SmbException)e).getNtStatus()){
                case NtStatus.NT_STATUS_NO_SUCH_FILE: case NtStatus.NT_STATUS_OBJECT_NAME_NOT_FOUND:
                case NtStatus.NT_STATUS_OBJECT_PATH_NOT_FOUND: case NtStatus.NT_STATUS_BAD_NETWORK_NAME: return 2;
                case NtStatus.NT_STATUS_ACCESS_DENIED: case NtStatus.NT_STATUS_NETWORK_ACCESS_DENIED:
                case NtStatus.NT_STATUS_LOGON_FAILURE: return 13;
                case NtStatus.NT_STATUS_NOT_A_DIRECTORY: return 20;
                case NtStatus.NT_STATUS_FILE_IS_A_DIRECTORY: return 21;
                case NtStatus.NT_STATUS_OBJECT_NAME_COLLISION:return 17;
                case NtStatus.NT_STATUS_DISK_FULL:return 28;
                case NtStatus.NT_STATUS_SHARING_VIOLATION:return 16;
                case 0xC0000101:return 39;
                case NtStatus.NT_STATUS_NETWORK_NAME_DELETED:return 107;
            }
        }
        return 5;
    }
    public static String message(Throwable error){
        switch(errno(error)){
            case 2:case 20:return "Server or folder not found. Check the network path.";
            case 13:return "Access denied. Check guest access or your sign-in.";
            case 110:case 113:case 107:return "Server unavailable. Check Wi-Fi and the address.";
            default:return "Could not open the share. Check permissions and SMB version.";
        }
    }
}
