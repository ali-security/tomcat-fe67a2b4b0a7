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
package org.apache.catalina.session;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;

import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import org.apache.catalina.Manager;
import org.apache.catalina.Session;
import org.apache.tomcat.unittest.TesterContext;
import org.apache.tomcat.unittest.TesterServletContext;
import org.apache.tomcat.util.http.fileupload.FileUtils;

/**
 * Confirms that {@link FileStore} only ever operates on session files that are
 * genuinely located inside its storage directory (CVE-2020-9484).
 * <p>
 * The session ID is used to construct the name of the persistence file. A
 * session ID containing <code>../</code> must not be able to make the store
 * load (deserialize), remove or overwrite a file outside of the storage
 * directory.
 */
public class TestFileStore {

    private static final String STORAGE_DIR_NAME = "SESS_TEMP_TFS";

    private static final String OUTSIDE_SESSION_ID = "outside";
    private static final String VALID_SESSION_ID = "tmp1";

    /* Session ID that escapes the storage directory into its parent */
    private static final String TRAVERSAL_INTO_PARENT_DIR = ".." + File.separator + OUTSIDE_SESSION_ID;

    private final Manager manager = new StandardManager();

    private File base;
    private File storageDir;
    private File outsideSessionFile;
    private File validSessionFile;
    private FileStore fileStore;


    @Before
    public void setUp() throws Exception {
        base = Files.createTempDirectory("TestFileStore").toFile();

        storageDir = new File(base, STORAGE_DIR_NAME);
        Assert.assertTrue(storageDir.mkdir());

        TesterContext testerContext = new TesterContext();
        testerContext.setServletContext(new TesterServletContext());
        manager.setContext(testerContext);

        // A store rooted outside of the storage directory is used to plant a
        // session file there that is genuinely loadable, so that a successful
        // escape from the storage directory is unambiguous.
        FileStore outsideStore = new FileStore();
        outsideStore.setManager(manager);
        outsideStore.setDirectory(base.getAbsolutePath());
        outsideStore.save(createSession(OUTSIDE_SESSION_ID));
        outsideSessionFile = new File(base, OUTSIDE_SESSION_ID + ".session");
        Assert.assertTrue(outsideSessionFile.isFile());

        fileStore = new FileStore();
        fileStore.setManager(manager);
        fileStore.setDirectory(storageDir.getAbsolutePath());
        fileStore.save(createSession(VALID_SESSION_ID));
        validSessionFile = new File(storageDir, VALID_SESSION_ID + ".session");
        Assert.assertTrue(validSessionFile.isFile());
    }


    @After
    public void tearDown() throws IOException {
        if (base != null && base.exists()) {
            FileUtils.deleteDirectory(base);
        }
    }


    private Session createSession(String id) {
        StandardSession session = new StandardSession(manager);
        session.setValid(true);
        session.setCreationTime(System.currentTimeMillis());
        session.setMaxInactiveInterval(60);
        session.setId(id, false);
        return session;
    }


    /**
     * A session ID that traverses out of the storage directory into its parent
     * must not allow an arbitrary file to be deserialized.
     */
    @Test
    public void testLoadFromParentDirectory() throws Exception {
        Assert.assertNull(fileStore.load(TRAVERSAL_INTO_PARENT_DIR));
    }


    /**
     * A session ID that traverses out of the storage directory into its parent
     * must not allow an arbitrary file to be deleted.
     */
    @Test
    public void testRemoveFromParentDirectory() throws Exception {
        fileStore.remove(TRAVERSAL_INTO_PARENT_DIR);

        Assert.assertTrue("Session file outside the storage directory was removed",
                outsideSessionFile.isFile());
    }


    /**
     * A session ID that traverses out of the storage directory into its parent
     * must not allow an arbitrary file to be overwritten.
     */
    @Test
    public void testSaveToParentDirectory() throws Exception {
        byte[] original = Files.readAllBytes(outsideSessionFile.toPath());

        fileStore.save(createSession(TRAVERSAL_INTO_PARENT_DIR));

        Assert.assertArrayEquals("Session file outside the storage directory was overwritten",
                original, Files.readAllBytes(outsideSessionFile.toPath()));
    }


    /**
     * The attack is delivered as the requested session ID (e.g. the session
     * cookie) which the {@link PersistentManager} uses to swap the session in
     * from its store. A traversal session ID must not result in a file outside
     * of the storage directory being deserialized and used as a session.
     */
    @Test
    public void testPersistentManagerFindSessionTraversal() throws Exception {
        PersistentManager persistentManager = new PersistentManager();
        TesterContext testerContext = new TesterContext();
        testerContext.setServletContext(new TesterServletContext());
        persistentManager.setContext(testerContext);

        FileStore store = new FileStore();
        store.setDirectory(storageDir.getAbsolutePath());
        persistentManager.setStore(store);

        Assert.assertNull(persistentManager.findSession(TRAVERSAL_INTO_PARENT_DIR));
        Assert.assertTrue(outsideSessionFile.isFile());
    }


    /**
     * Sessions that really are inside the storage directory must still be
     * loaded and removed.
     */
    @Test
    public void testSessionInsideStorageDirectory() throws Exception {
        Session session = fileStore.load(VALID_SESSION_ID);
        Assert.assertNotNull(session);
        Assert.assertEquals(VALID_SESSION_ID, session.getIdInternal());
        Assert.assertEquals(1, fileStore.getSize());
        Assert.assertArrayEquals(new String[] { VALID_SESSION_ID }, fileStore.keys());

        fileStore.remove(VALID_SESSION_ID);
        Assert.assertFalse("Session file inside the storage directory was not removed",
                validSessionFile.exists());
    }
}
