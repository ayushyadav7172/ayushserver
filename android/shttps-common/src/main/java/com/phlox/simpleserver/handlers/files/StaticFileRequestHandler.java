package com.phlox.simpleserver.handlers.files;

import com.phlox.server.platform.MimeTypeMap;
import com.phlox.server.request.Request;
import com.phlox.server.request.RequestContext;
import com.phlox.server.responses.Response;
import com.phlox.server.responses.StandardResponses;
import com.phlox.server.utils.HTTPUtils;
import com.phlox.server.utils.SHTTPSLoggerProxy;
import com.phlox.server.utils.docfile.DocumentFile;
import com.phlox.simpleserver.SHTTPSConfig;
import com.phlox.simpleserver.auth.AuthManager;
import com.phlox.simpleserver.auth.User;
import com.phlox.simpleserver.auth.UserStore;
import com.phlox.simpleserver.handlers.files.webdav.LockManager;
import com.phlox.simpleserver.utils.DocumentFileUtils;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.List;

public class StaticFileRequestHandler extends BaseFileRequestHandler {
    public static final String DOWNLOAD_OPERATION = "DOWNLOAD";

    private static final SHTTPSLoggerProxy.Logger logger = SHTTPSLoggerProxy.getLogger(StaticFileRequestHandler.class);

    protected final List<String> allowedMethods =
            List.of(Request.METHOD_GET, Request.METHOD_HEAD);

    public StaticFileRequestHandler(SHTTPSConfig config, AuthManager authManager, UserStore userStore, LockManager locks) {
        super(config, authManager, userStore, locks);
    }

    @Override
    public Response handleRequest(RequestContext context, Request request) throws Exception {
        if (!allowedMethods.contains(request.method)) {
            return StandardResponses.METHOD_NOT_ALLOWED(allowedMethods.toArray(new String[0]));
        }

        String queryPath = request.queryParams.get("path");
        String destPath = queryPath != null ? queryPath : request.path;
        if (!destPath.startsWith("/"))  {
            destPath = "/"+destPath;
        }
        DocumentFile root = config.getRootDir();
        User user = checkUser(context);
        DocumentFile file = DocumentFileUtils.findChildByPath(root, destPath, user);
        if (file == null || file.isDirectory()) {
            return null;
        }

        if (checkIsForbidden(user, destPath, DOWNLOAD_OPERATION, null, User.FileSystemRights.READ))
            return StandardResponses.FORBIDDEN();

        String ifModifiedSinceStr = request.headers.get(Request.HEADER_IF_MODIFIED_SINCE);
        if (ifModifiedSinceStr != null) {
            Date date = null;
            try {
                date = HTTPUtils.getHTTPDateFormat().parse(ifModifiedSinceStr);
            } catch (Exception e) { logger.stackTrace(e); }

            if (date != null && (file.lastModified() / 1000) <= (date.getTime() / 1000)) {//comparing skipping milliseconds
                return StandardResponses.NOT_MODIFIED(file.lastModified());
            }
        }
        String type = "application/octet-stream";
        if (file.getType() != null) {
            type = file.getType();
        } else {
            String extension = MimeTypeMap.getInstance().getFileExtensionFromUrl(file.getUri());
            if (extension != null) {
                String mimeTypeFromExtension = MimeTypeMap.getInstance().getMimeTypeFromExtension(extension);
                if (mimeTypeFromExtension != null) {
                    type = mimeTypeFromExtension;
                }
            }
        }
        if (HTTPUtils.isTextContentType(type)) {
            String charset = config.getDefaultTextCharset();
            if (charset == null || charset.isEmpty()) {
                charset = StandardCharsets.UTF_8.name();
            }
            type += "; charset=" + charset;
        }
        Response response = makeFileResponse(file, type, request);

        return response;
    }

    /** Shared raw-file response used by downloads and Direct Raw playback. */
    public static Response makeFileResponse(DocumentFile file, String type, Request request) throws IOException {
        long total = file.length();
        long modified = file.lastModified();
        String lastModified = modified > 0 ? HTTPUtils.getHTTPDateFormat().format(new Date(modified)) : null;
        String range = request.headers.get(Request.HEADER_RANGE);
        String ifRange = request.headers.get("if-range");

        // An unknown validator or changed representation requires a fresh full response.
        // We use Last-Modified instead of inventing a strong ETag from file metadata.
        if (ifRange != null && !ifRange.equals(lastModified)) range = null;

        Response response;
        if (Request.METHOD_HEAD.equals(request.method)) {
            response = new Response(type, total, null);
        } else {
            List<HTTPUtils.Range> ranges = range == null ? null : HTTPUtils.parseRangeHeader(range, total);
            if (ranges != null && !ranges.isEmpty()) {
                HTTPUtils.Range r = ranges.get(0);
                // Position the source before sending a successful 206 response.
                InputStream input = file.openInputStream(r.start);
                if (input == null) throw new IOException("File stream unavailable");
                RangedFileResponse ranged = new RangedFileResponse(type, r.length, input, true);
                ranged.ranges = ranges;
                ranged.code = 206;
                ranged.phrase = "Partial Content";
                ranged.headers.add(Response.HEADER_CONTENT_RANGE, "bytes " + r.start + "-" + r.end + "/" + total);
                response = ranged;
            } else if (isSingleByteRange(range)) {
                response = new Response(416, "Range Not Satisfiable");
                response.headers.add(Response.HEADER_CONTENT_RANGE, "bytes */" + total);
            } else {
                InputStream input = file.openInputStream();
                if (input == null) throw new IOException("File stream unavailable");
                response = new Response(type, total, new BufferedInputStream(input));
            }
        }

        response.headers.add(Response.HEADER_ACCEPT_RANGES, "bytes");
        if (lastModified != null) response.headers.add(Response.HEADER_LAST_MODIFIED, lastModified);
        if (request.queryParams.containsKey("download")) {
            response.headers.add(Response.HEADER_CONTENT_DISPOSITION, "attachment; filename=\"" + file.getName().replace("\"", "_").replace("\r", "_").replace("\n", "_") + "\"");
        }
        return response;
    }

    public static boolean isSingleByteRange(String value) {
        return value != null && value.matches("(?i)bytes\\s*=\\s*(?:[0-9]{1,18}\\s*-\\s*[0-9]{0,18}|-\\s*[0-9]{1,18})\\s*");
    }

    public static class RangedFileResponse extends Response {
        public List<HTTPUtils.Range> ranges;

        private final boolean positioned;
        public RangedFileResponse(String contentType, long contentLength, InputStream stream) {
            this(contentType, contentLength, stream, false);
        }
        public RangedFileResponse(String contentType, long contentLength, InputStream stream, boolean positioned) {
            super(contentType, contentLength, stream);
            this.positioned = positioned;
        }

        @Override
        public void writeOut(OutputStream output) throws IOException {
            String header = makeResponseHeader();
            try (InputStream input = getStream()) {
                output.write(header.getBytes(StandardCharsets.UTF_8));
                output.flush();
                if (!positioned && input.skip(ranges.get(0).start) != ranges.get(0).start) {
                    throw new IOException("Can not skip to start position");
                }
                long toRead = ranges.get(0).length;
                byte[] buffer = new byte[20480];
                while (toRead > 0) {
                    int read = input.read(buffer, 0, (int) Math.min(buffer.length, toRead));
                    if (read < 0) throw new java.io.EOFException("File changed during transfer");
                    if (read == 0) continue;
                    output.write(buffer, 0, read);
                    toRead -= read;
                }
            }
        }
    }
}
