/*
 * Copyright 2016 Danish Maritime Authority.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *       http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.niord.core.mail;

import org.apache.commons.lang3.StringUtils;
import org.infinispan.Cache;
import org.niord.core.util.SameOriginFetch;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import jakarta.activation.DataSource;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * If you compose a mime message with attachments by
 * setting "MimeBodyPart.setDataHandler(new DataHandler(url))",
 * then the url will actually be fetched 2-3 times during
 * the process of sending the mail by javamail!!
 * <p></p>
 * To alleviate this behavior, this DataSource can
 * be used to wrap the original data source.
 * The content is only loaded once and then cached. 
 * <p></p>
 * A resource of more than {@link #MAX_BYTES} is not taken into memory: it has no content, like one that
 * cannot be fetched, and the cache remembers that it is too large.
 */
public class CachedUrlDataSource implements DataSource {
	
	final static String DEFAULT_CONTENT_TYPE 	= "application/octet-stream";
	final static String DEFAULT_NAME 			= "unknown";
	/** The most bytes of one resource taken into a mail: 10 MB */
	final static int MAX_BYTES = 10 * 1024 * 1024;
	final static Logger log = LoggerFactory.getLogger(CachedUrlDataSource.class);

	private Cache<URL, CachedUrlData> cache;
    private URL url;
    private CachedUrlData data;
    
    /**
     * Constructor
     * 
     * @param url the url of the attachment
     * @param cache the cache
     */
    public CachedUrlDataSource(URL url, Cache<URL, CachedUrlData> cache) {
    	this.url = url;
        this.cache = cache;
    }

    /**
     * Checks if the data is cached. Otherwise the URL data is loaded and cached
     * @return the URL data
     */
    protected synchronized CachedUrlData loadData() {
    	// Check if the attachment has been loaded already
    	if (data != null) {
    		return data;
    	}
    	
    	// Check if the attachment is stored in the global attachment cache. Asked for once: the cache holds a
    	// limited number of entries, so one that is there now may be gone a moment later
    	CachedUrlData cached = cache != null ? cache.get(url) : null;
    	if (cached != null) {
    		data = cached;
    		return data;
    	}

    	data = new CachedUrlData();
    	data.setUrl(url);
    	try {
    		// Resolve the name from the URL path
			String name = url.getPath();
			if (name.contains("/")) {
				name = name.substring(name.lastIndexOf("/") + 1);
			}
			data.setName(name);
    		    		
			// Only an http(s) URL is fetched, and a redirect only within its own origin (or to its host
			// with http and https switched, see SameOriginFetch): HtmlMail decides which origin a mail
			// may fetch from, and this keeps a redirect from leaving it.
			// Any other URL (file:, jar: ...) is not read, and fails like an unreachable one.
			String spec = url.toExternalForm();
			HttpURLConnection urlc = SameOriginFetch.open(spec, spec);    // gives it 15 seconds to respond

    		// Fetch the content type from the header
    		data.setContentType(urlc.getHeaderField("Content-Type"));
    		
    		// Load the content, and stop at the limit: the bytes are counted, since the length the answer names
    		// may be missing or wrong
            try (InputStream in = urlc.getInputStream()) {
                byte[] content = in.readNBytes(MAX_BYTES + 1);
                if (content.length > MAX_BYTES) {
                    data.setTooLarge(true);
                    log.warn("Not taken into the mail, larger than " + MAX_BYTES + " bytes: " + url);
                    // Do not wait for the rest
                    urlc.disconnect();
                } else {
                    data.setContent(content);
                }
            }
    	} catch (Exception ex) {
            // We don't really want to fail the mail if an attachment fails...
    	    log.warn("Silently failed loading mail attachment from " + url + ": " + ex.getMessage());
    	}
    	
    	// Cache the result
    	if (cache != null) {
    		cache.put(url, data);
    	}
    	
    	return data;
    }

    /** {@inheritDoc} */
    @Override
    public InputStream getInputStream() throws IOException {
        // A failed fetch leaves the content null (loadData() fails silently). Don't fail the mail:
        // serve an empty stream instead of NPE'ing in the ByteArrayInputStream constructor.
        byte[] content = loadData().getContent();
        return new ByteArrayInputStream(content != null ? content : new byte[0]);
    }

    /** {@inheritDoc} */
    @Override
    public OutputStream getOutputStream() throws IOException {
        throw new UnsupportedOperationException("Not implemented");
    }

    /** {@inheritDoc} */
    @Override
    public String getContentType() {
        return StringUtils.defaultIfBlank(loadData().getContentType(), DEFAULT_CONTENT_TYPE);
    }

    /** {@inheritDoc} */
    @Override
    public String getName() {
        return StringUtils.defaultIfBlank(loadData().getName(), DEFAULT_NAME);
    }
}