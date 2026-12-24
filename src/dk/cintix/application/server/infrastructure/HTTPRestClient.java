package dk.cintix.application.server.infrastructure;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.nio.charset.StandardCharsets;
import java.net.URL;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.zip.GZIPInputStream;

/**
 *
 * @author migo
 */
public class HTTPRestClient {

    private static final Logger logger = Logger.getLogger(HTTPRestClient.class.getName());
    private static final String CONTENT_XML = "application/xml";
    private static final String CONTENT_JSON = "application/json";
    private Map<String, String> headersMap = new LinkedHashMap<>();
    private Map<String, String> responseHeadersMap = new LinkedHashMap<>();

    public synchronized Map<String, String> getResponseHeadersMap() {
        return responseHeadersMap;
    }

    public String getHost() {
        return host;
    }

    public Map<String, String> getHeadersMap() {
        return headersMap;
    }

    public void setHeadersMap(Map<String, String> headersMap) {
        this.headersMap = headersMap;
    }

    public synchronized int getReponseCode() {
        return reponseCode;
    }

    public synchronized void setReponseCode(int reponseCode) {
        this.reponseCode = reponseCode;
    }

    public enum HTTPContentType {
        APPLICATION_JSON("application/json"),
        APPLICATION_XML("application/xml"),
        APPLICATION_BINARY("application/octet-stream"),
        APPLICATION_FORM("application/x-www-form-urlencoded"),
        APPLICATION_DEFAULT("text/html");

        private final String value;

        private HTTPContentType(String value) {
            this.value = value;
        }

        @Override
        public String toString() {
            return value;
        }
    }

    private String host;
    private final HTTPContentType content;
    private int reponseCode;
    private String location;

    private int readTimeOut = 16000 * 2;
    private int connectionTimeOut = 16000;

    public HTTPRestClient(String host, HTTPContentType content) {
        this.host = host;
        this.content = content;
    }

    public void setHost(String host) {
        this.host = host;
    }

    public int getReadTimeOut() {
        return readTimeOut;
    }

    public void setReadTimeOut(int readTimeOut) {
        this.readTimeOut = readTimeOut;
    }

    public int getConnectionTimeOut() {
        return connectionTimeOut;
    }

    public synchronized String getLocation() {
        return location;
    }

    public void setConnectionTimeOut(int connectionTimeOut) {
        this.connectionTimeOut = connectionTimeOut;
    }

    public String get(String path) {
        return action("GET", path, null);
    }

    public String post(String path, String data) {
        return action("POST", path, data);
    }

    public String put(String path, String data) {
        return action("PUT", path, data);
    }

    public String delete(String path) {
        return action("DELETE", path, null);
    }

    public synchronized InputStream download(String path) {
        HttpURLConnection urlConnection = null;
        try {
            URL remoteURL = new URL(host + path);
            urlConnection = (HttpURLConnection) remoteURL.openConnection();

            urlConnection.setRequestMethod("GET");
            urlConnection.setUseCaches(false);
            urlConnection.setDefaultUseCaches(false);

            urlConnection.setConnectTimeout(connectionTimeOut);
            urlConnection.setReadTimeout(readTimeOut);

            StringBuilder sb = new StringBuilder();

            if (content != HTTPContentType.APPLICATION_DEFAULT) {
                urlConnection.setRequestProperty("Content-Type", content.toString());
                if (content != HTTPContentType.APPLICATION_BINARY) {
                    urlConnection.setRequestProperty("Accept", content.toString());
                } else {
                    urlConnection.setRequestProperty("Accept", "*/*");
                }
            }

            urlConnection.connect();
            reponseCode = urlConnection.getResponseCode();
            InputStream isr;

            try {
                if ("gzip".equalsIgnoreCase(urlConnection.getHeaderField("Content-Encoding"))) {
                    isr = new GZIPInputStream(urlConnection.getInputStream());
                } else {
                    isr = urlConnection.getInputStream();
                }
            } catch (IOException ioException) {
                InputStream errorStream = urlConnection.getErrorStream();
                if (errorStream == null) {
                    isr = null;
                } else if ("gzip".equalsIgnoreCase(urlConnection.getHeaderField("Content-Encoding"))) {
                    isr = new GZIPInputStream(errorStream);
                } else {
                    isr = errorStream;
                }
                logger.log(Level.SEVERE, "download() threw an ioException", ioException);
            }

            if (isr == null) {
                urlConnection.disconnect();
            }
            return isr;

        } catch (Exception e) {
            if (urlConnection != null) {
                urlConnection.disconnect();
            }
            logger.log(Level.SEVERE, "download() threw an exception", e);

        }
        return null;

    }

    public synchronized String action(String method, String path, String data) {
        HttpURLConnection urlConnection = null;
        try {
            URL remoteURL = new URL(host + path);
            urlConnection = (HttpURLConnection) remoteURL.openConnection();
            urlConnection.setInstanceFollowRedirects(true);
            urlConnection.setRequestMethod(method);
            urlConnection.setUseCaches(false);
            urlConnection.setDefaultUseCaches(false);
            urlConnection.setConnectTimeout(connectionTimeOut);
            urlConnection.setReadTimeout(readTimeOut);

            StringBuilder sb = new StringBuilder();

            if (content != HTTPContentType.APPLICATION_DEFAULT) {
                urlConnection.setRequestProperty("Content-Type", content.toString());
                if (content != HTTPContentType.APPLICATION_BINARY) {
                    urlConnection.setRequestProperty("Accept", content.toString());
                } else {
                    urlConnection.setRequestProperty("Accept", "*/*");
                }
            }

            if (headersMap != null && headersMap.size() > 0) {
                for (String hKey : headersMap.keySet()) {
                    if (!hKey.isEmpty()) {
                        urlConnection.setRequestProperty(hKey, headersMap.get(hKey));
                    }
                }
            }

            if (data != null && !data.isEmpty()) {
                urlConnection.setDoOutput(true);
                urlConnection.connect();
                OutputStream outputStream = urlConnection.getOutputStream();
                outputStream.write(data.getBytes(StandardCharsets.UTF_8));
                outputStream.flush();
            } else {
                urlConnection.connect();
            }

            reponseCode = urlConnection.getResponseCode();
            location = urlConnection.getHeaderField("Location");
            InputStreamReader isr = null;

            try {
                if ("gzip".equalsIgnoreCase(urlConnection.getHeaderField("Content-Encoding"))) {
                    isr = new InputStreamReader(new GZIPInputStream(urlConnection.getInputStream()), StandardCharsets.UTF_8);
                } else {
                    isr = new InputStreamReader(urlConnection.getInputStream(), StandardCharsets.UTF_8);
                }
            } catch (IOException ioException) {
                InputStream errorStream = urlConnection.getErrorStream();
                if (errorStream != null) {
                    if ("gzip".equalsIgnoreCase(urlConnection.getHeaderField("Content-Encoding"))) {
                        isr = new InputStreamReader(new GZIPInputStream(errorStream), StandardCharsets.UTF_8);
                    } else {
                        isr = new InputStreamReader(errorStream, StandardCharsets.UTF_8);
                    }
                }
            }

            responseHeadersMap = new LinkedHashMap<>();
            responseHeadersMap.put("Response", "" + reponseCode);

            for (String headerKey : urlConnection.getHeaderFields().keySet()) {
                if (headerKey != null) {
                    responseHeadersMap.put(headerKey, urlConnection.getHeaderField(headerKey));
                }
            }

            if (isr == null) {
                urlConnection.disconnect();
                return sb.toString();
            }

            int numCharsRead;
            char[] charArray = new char[2048];
            while ((numCharsRead = isr.read(charArray)) > 0) {
                sb.append(charArray, 0, numCharsRead);
            }

            isr.close();
            urlConnection.disconnect();
            return sb.toString();

        } catch (Exception e) {
            if (urlConnection != null) {
                urlConnection.disconnect();
            }
            logger.log(Level.SEVERE, "action() threw an exception", e);

        }
        return null;
    }

    public synchronized int getHttpReponseCode() {
        return reponseCode;
    }

}
