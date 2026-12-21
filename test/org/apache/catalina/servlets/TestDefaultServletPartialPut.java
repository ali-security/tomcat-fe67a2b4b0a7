/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.apache.catalina.servlets;

import java.io.File;
import java.io.FilenameFilter;
import java.io.IOException;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import javax.servlet.ServletContext;
import javax.servlet.ServletException;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import org.junit.Assert;
import org.junit.Test;

import static org.apache.catalina.startup.SimpleHttpClient.CRLF;
import org.apache.catalina.Context;
import org.apache.catalina.Wrapper;
import org.apache.catalina.startup.ExpandWar;
import org.apache.catalina.startup.SimpleHttpClient;
import org.apache.catalina.startup.Tomcat;
import org.apache.catalina.startup.TomcatBaseTest;
import org.apache.tomcat.util.buf.ByteChunk;

public class TestDefaultServletPartialPut extends TomcatBaseTest {

    private static final String START_TEXT = "Starting text";
    private static final String START_LEN = Integer.toString(START_TEXT.length());
    private static final String PATCH_TEXT = "Ending *";
    private static final String PATCH_LEN = Integer.toString(PATCH_TEXT.length());
    private static final String END_TEXT = "Ending * text";

    private static final String TEMP_FILE_PREFIX = "put-part-";

    private File tempDocBase;


    @Override
    public void setUp() throws Exception {
        super.setUp();
        tempDocBase = Files.createTempDirectory(getTemporaryDirectory().toPath(), "put").toFile();
    }


    @Override
    public void tearDown() throws Exception {
        try {
            super.tearDown();
        } finally {
            ExpandWar.deleteDir(tempDocBase, false);
        }
    }


    @Test
    public void testPartialPutTempFileIsNotPredictable() throws Exception {
        Context ctxt = startWritableDefaultServlet();
        File tempDir = getContextTempDir(ctxt);

        File subDir = new File(tempDocBase, "dir");
        Assert.assertTrue(subDir.mkdir());

        String target = "/dir/test.txt";

        PutClient putClient = new PutClient(getPort());

        putClient.connect();
        putClient.setRequest(new String[] {
                "PUT " + target + " HTTP/1.1" + CRLF +
                "Host: localhost:" + getPort() + CRLF +
                "Content-Length: " + START_LEN + CRLF +
                CRLF +
                START_TEXT
        });
        putClient.processRequest(false);
        Assert.assertTrue(putClient.getResponseLine(), putClient.responseLineStartsWith("HTTP/1.1 201 "));
        putClient.disconnect();
        putClient.reset();

        putClient.connect();
        putClient.setRequest(new String[] {
                "PUT " + target + " HTTP/1.1" + CRLF +
                "Host: localhost:" + getPort() + CRLF +
                "Content-Range: bytes 0-" + PATCH_LEN + "/" + START_LEN + CRLF +
                "Content-Length: " + PATCH_LEN + CRLF +
                CRLF +
                PATCH_TEXT
        });
        putClient.processRequest(false);
        Assert.assertTrue(putClient.getResponseLine(), putClient.responseLineStartsWith("HTTP/1.1 204 "));
        putClient.disconnect();

        File predictable = new File(tempDir, target.replace('/', '.'));
        Assert.assertFalse("Partial PUT created a temporary file with the predictable name [" +
                predictable.getName() + "] in the ServletContext temporary directory",
                predictable.exists());

        Assert.assertEquals("Partial PUT left a temporary file behind",
                0, listTempFiles(tempDir).length);

        Assert.assertEquals(END_TEXT, getResource(target));
    }


    @Test
    public void testPartialPutCannotPlantSessionFile() throws Exception {
        Context ctxt = startWritableDefaultServlet();
        File tempDir = getContextTempDir(ctxt);

        String target = "/sessions/DEADBEEF.session";
        String payload = "serialized-session-payload";
        String payloadLen = Integer.toString(payload.length());

        PutClient putClient = new PutClient(getPort());
        putClient.connect();
        putClient.setRequest(new String[] {
                "PUT " + target + " HTTP/1.1" + CRLF +
                "Host: localhost:" + getPort() + CRLF +
                "Content-Range: bytes 0-" + (payload.length() - 1) + "/" + payloadLen + CRLF +
                "Content-Length: " + payloadLen + CRLF +
                CRLF +
                payload
        });
        putClient.processRequest(false);
        Assert.assertTrue(putClient.getResponseLine(),
                putClient.responseLineStartsWith("HTTP/1.1 409 "));
        putClient.disconnect();

        File planted = new File(tempDir, target.replace('/', '.'));
        Assert.assertFalse("Partial PUT planted [" + planted.getName() +
                "] in the ServletContext temporary directory", planted.exists());

        String[] sessionFiles = tempDir.list(new FilenameFilter() {
            @Override
            public boolean accept(File dir, String name) {
                return name.endsWith(".session");
            }
        });
        Assert.assertNotNull(sessionFiles);
        Assert.assertEquals("Partial PUT created a file that FileStore would load as a session",
                0, sessionFiles.length);

        Assert.assertEquals("Partial PUT left a temporary file behind",
                0, listTempFiles(tempDir).length);
    }


    @Test
    public void testPartialPutTempFileIsNotSharedByEquivalentPaths() throws Exception {
        Context ctxt = startWritableDefaultServlet();
        File tempDir = getContextTempDir(ctxt);

        File subDir = new File(tempDocBase, "a");
        Assert.assertTrue(subDir.mkdir());

        String attackerTarget = "/a.b.txt";
        String victimTarget = "/a/b.txt";

        String attackerText = "EVILEVILEVILEVIL";
        String victimStartText = "AB";
        String victimPatchText = "GOOD";
        int totalLen = attackerText.length();

        PutClient putClient = new PutClient(getPort());

        putClient.connect();
        putClient.setRequest(new String[] {
                "PUT " + attackerTarget + " HTTP/1.1" + CRLF +
                "Host: localhost:" + getPort() + CRLF +
                "Content-Range: bytes 0-" + (totalLen - 1) + "/" + totalLen + CRLF +
                "Content-Length: " + attackerText.length() + CRLF +
                CRLF +
                attackerText
        });
        putClient.processRequest(false);
        Assert.assertTrue(putClient.getResponseLine(), putClient.responseLineStartsWith("HTTP/1.1 201 "));
        putClient.disconnect();
        putClient.reset();

        putClient.connect();
        putClient.setRequest(new String[] {
                "PUT " + victimTarget + " HTTP/1.1" + CRLF +
                "Host: localhost:" + getPort() + CRLF +
                "Content-Length: " + victimStartText.length() + CRLF +
                CRLF +
                victimStartText
        });
        putClient.processRequest(false);
        Assert.assertTrue(putClient.getResponseLine(), putClient.responseLineStartsWith("HTTP/1.1 201 "));
        putClient.disconnect();
        putClient.reset();

        putClient.connect();
        putClient.setRequest(new String[] {
                "PUT " + victimTarget + " HTTP/1.1" + CRLF +
                "Host: localhost:" + getPort() + CRLF +
                "Content-Range: bytes " + (totalLen - victimPatchText.length()) + "-" +
                        (totalLen - 1) + "/" + totalLen + CRLF +
                "Content-Length: " + victimPatchText.length() + CRLF +
                CRLF +
                victimPatchText
        });
        putClient.processRequest(false);
        Assert.assertTrue(putClient.getResponseLine(), putClient.responseLineStartsWith("HTTP/1.1 204 "));
        putClient.disconnect();

        String victimContent = getResource(victimTarget);

        Assert.assertFalse("Content from a partial PUT to [" + attackerTarget +
                "] leaked into the resource written by a partial PUT to [" + victimTarget +
                "]. Resource content was [" + victimContent + "]",
                victimContent.contains(attackerText.substring(0, 4)));

        Assert.assertEquals(totalLen, victimContent.length());
        Assert.assertTrue(victimContent, victimContent.startsWith(victimStartText));
        Assert.assertTrue(victimContent, victimContent.endsWith(victimPatchText));

        Assert.assertEquals("Partial PUT left a temporary file behind",
                0, listTempFiles(tempDir).length);
    }


    @Test
    public void testPartialPutTempFileRemovedOnIncompleteBody() throws Exception {
        PutTrackingDefaultServlet servlet = new PutTrackingDefaultServlet();
        Context ctxt = startWritableDefaultServlet(servlet);
        File tempDir = getContextTempDir(ctxt);

        String target = "/truncated.txt";
        String partialBody = "Only part of the body";

        try (Socket socket = new Socket("localhost", getPort())) {
            OutputStream os = socket.getOutputStream();
            String request =
                    "PUT " + target + " HTTP/1.1" + CRLF +
                    "Host: localhost:" + getPort() + CRLF +
                    "Content-Range: bytes 0-99/100" + CRLF +
                    "Content-Length: 100" + CRLF +
                    "Connection: close" + CRLF +
                    CRLF +
                    partialBody;
            os.write(request.getBytes(StandardCharsets.ISO_8859_1));
            os.flush();
            socket.shutdownOutput();

            Assert.assertTrue("Partial PUT did not complete",
                    servlet.putComplete.await(30, TimeUnit.SECONDS));
        }

        Assert.assertTrue("Partial PUT was expected to fail", servlet.putFailed);

        File predictable = new File(tempDir, target.replace('/', '.'));
        Assert.assertFalse("Failed partial PUT left [" + predictable.getName() +
                "] in the ServletContext temporary directory", predictable.exists());

        Assert.assertEquals("Failed partial PUT left a temporary file behind",
                0, listTempFiles(tempDir).length);
    }


    private Context startWritableDefaultServlet() throws Exception {
        return startWritableDefaultServlet(new DefaultServlet());
    }


    private Context startWritableDefaultServlet(DefaultServlet servlet) throws Exception {
        Tomcat tomcat = getTomcatInstance();
        Context ctxt = tomcat.addContext("", tempDocBase.getAbsolutePath());

        Wrapper w = Tomcat.addServlet(ctxt, "default", servlet);
        w.addInitParameter("readonly", "false");
        ctxt.addServletMappingDecoded("/", "default");

        tomcat.start();

        ctxt.getResources().setCachingAllowed(false);

        return ctxt;
    }


    private static File getContextTempDir(Context ctxt) {
        File tempDir = (File) ctxt.getServletContext().getAttribute(ServletContext.TEMPDIR);
        Assert.assertNotNull(tempDir);
        Assert.assertTrue(tempDir.isDirectory());
        return tempDir;
    }


    private static String[] listTempFiles(File tempDir) {
        String[] result = tempDir.list(new FilenameFilter() {
            @Override
            public boolean accept(File dir, String name) {
                return name.startsWith(TEMP_FILE_PREFIX);
            }
        });
        Assert.assertNotNull(result);
        return result;
    }


    private String getResource(String target) throws Exception {
        ByteChunk responseBody = new ByteChunk();
        int rc = getUrl("http://localhost:" + getPort() + target, responseBody, null);
        Assert.assertEquals(200, rc);
        return new String(responseBody.getBytes(), responseBody.getStart(),
                responseBody.getLength(), StandardCharsets.ISO_8859_1);
    }


    private static class PutClient extends SimpleHttpClient {

        PutClient(int port) {
            setPort(port);
        }


        @Override
        public boolean isResponseBodyOK() {
            return false;
        }
    }


    private static class PutTrackingDefaultServlet extends DefaultServlet {

        private static final long serialVersionUID = 1L;

        private final CountDownLatch putComplete = new CountDownLatch(1);
        private volatile boolean putFailed = false;

        @Override
        protected void doPut(HttpServletRequest req, HttpServletResponse resp)
                throws ServletException, IOException {
            try {
                super.doPut(req, resp);
            } catch (IOException | ServletException | RuntimeException e) {
                putFailed = true;
                throw e;
            } finally {
                putComplete.countDown();
            }
        }
    }
}
