package org.codelibs.jcifs.smb.impl;

import java.io.IOException;
import org.codelibs.jcifs.smb.internal.smb2.create.Smb2CloseRequest;
import org.codelibs.jcifs.smb.internal.smb2.create.Smb2CreateRequest;
import org.codelibs.jcifs.smb.internal.smb2.io.Smb2FlushRequest;

/**
 * Small adapter for jcifs 3.0.6's package-private handles. Never use SmbFile.delete()
 * for POSIX unlink or rmdir. That API recurses and also clears read-only attributes.
 */
public final class SingleEntry {
    private SingleEntry() {}
    public static void create(SmbFile file) throws IOException {
        try (SmbTreeHandleImpl tree = file.ensureTreeConnected()) {
            if (!tree.isSMB2()) throw new IOException("Read only");
            String path = file.getUncPath().substring(1);
            Smb2CreateRequest req = new Smb2CreateRequest(tree.getConfig(), path);
            req.setCreateOptions(Smb2CreateRequest.FILE_NON_DIRECTORY_FILE);
            req.setDesiredAccess(2);
            req.setCreateDisposition(Smb2CreateRequest.FILE_CREATE);
            req.chain(new Smb2CloseRequest(tree.getConfig(), path));
            tree.send(req);
        }
    }

    public static void remove(SmbFile file, boolean directory) throws IOException {
        String path = file.getUncPath();
        if (!path.startsWith("\\") || path.length() < 2) throw new IOException("Invalid path");
        try (SmbTreeHandleImpl tree = file.ensureTreeConnected()) {
            if (!tree.isSMB2()) throw new IOException("Legacy share is read only");
            Smb2CreateRequest request = new Smb2CreateRequest(tree.getConfig(), path.substring(1));
            request.setDesiredAccess(0x10000);
            request.setCreateOptions(Smb2CreateRequest.FILE_DELETE_ON_CLOSE |
                (directory ? Smb2CreateRequest.FILE_DIRECTORY_FILE : Smb2CreateRequest.FILE_NON_DIRECTORY_FILE));
            request.setCreateDisposition(Smb2CreateRequest.FILE_OPEN);
            request.chain(new Smb2CloseRequest(tree.getConfig(), path.substring(1)));
            tree.send(request);
        }
        // Some servers report close as successful when a directory is still nonempty.
        if (directory) {
            try (SmbFile check = new SmbFile(file.getPath(), file.getContext())) {
                if (check.exists()) throw new SmbException(0xC0000101, null);
            }
        }
    }

    public static void sync(SmbRandomAccessFile file) throws IOException {
        try (SmbFileHandleImpl handle = file.ensureOpen(); SmbTreeHandleImpl tree = handle.getTree()) {
            if (tree.isSMB2()) tree.send(new Smb2FlushRequest(tree.getConfig(), handle.getFileId()));
        }
    }
}
