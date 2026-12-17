package com.extra.han.astradrives;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.regex.Pattern;

/** A typed network folder is data. It cannot carry URL options, credentials, or mount arguments. */
public final class SharePath {
    public final String host;
    public final String folder;
    private static final Pattern LABEL = Pattern.compile("[a-zA-Z0-9_](?:[a-zA-Z0-9_-]{0,61}[a-zA-Z0-9_])?");
    public SharePath(String host, String folder) {
        this.host = host.trim().toLowerCase(Locale.ROOT);
        if (!validHost(this.host)) throw new IllegalArgumentException("Enter a server name or IPv4 address");
        String path = folder.trim().replace('\\', '/');
        while (path.endsWith("/")) path = path.substring(0, path.length()-1);
        if (path.length() > 1024 || path.isEmpty()) throw new IllegalArgumentException("Enter the shared folder name");
        for (String part : path.split("/",-1)) checkName(part);
        if (path.split("/")[0].equalsIgnoreCase("IPC$")) throw new IllegalArgumentException("Choose a disk share");
        this.folder = path;
    }
    public static SharePath parse(String input) {
        String path = input.trim().replace('\\','/');
        if (path.regionMatches(true,0,"smb://",0,6)) path = path.substring(6);
        else if (path.startsWith("//")) path = path.substring(2);
        int slash = path.indexOf('/');
        if (slash <= 0) throw new IllegalArgumentException("Use server slash share");
        return new SharePath(path.substring(0,slash), path.substring(slash+1));
    }
    public static boolean validHost(String host) {
        if (host == null || host.isEmpty() || host.length() > 253) return false;
        String[] parts = host.split("\\.",-1);
        for (String part:parts) if (!LABEL.matcher(part).matches()) return false;
        if (host.matches("[0-9.]+")) {
            if (parts.length != 4) return false;
            for (String s:parts) if (s.length()>3 || (s.length()>1 && s.startsWith("0")) || Integer.parseInt(s)>255) return false;
            int first = Integer.parseInt(parts[0]);
            if (first == 0 || first >= 224 || first == 127) return false;
        }
        return true;
    }
    public static boolean validName(String part) {
        if (part.isEmpty() || part.endsWith(".") || part.endsWith(" ") || part.getBytes(StandardCharsets.UTF_8).length>255) return false;
        for (int i=0;i<part.length();i++) {
            char c=part.charAt(i);
            if (Character.isISOControl(c) || "\\/:*?\"<>|".indexOf(c)>=0 || c=='\uFFFD' || (c>='\u202A' && c<='\u202E') ||
                (c>='\u2066' && c<='\u2069')) return false;
        }
        return true;
    }
    public static void checkName(String value) {
        if (!validName(value)) throw new IllegalArgumentException("Use a valid folder name without dots for parent folders");
    }
    @Override public String toString() { return host+"/"+folder; }
}
