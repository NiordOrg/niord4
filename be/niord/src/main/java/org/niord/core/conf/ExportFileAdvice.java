/*
 * Copyright 2024 Danish Maritime Authority.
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
package org.niord.core.conf;

import org.apache.commons.lang3.StringUtils;
import org.niord.core.web.ExportFile;
import org.springframework.core.MethodParameter;
import org.springframework.http.ContentDisposition;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice;

import java.util.Map;

/**
 * Sends the answer of a handler marked {@link ExportFile} as a file to download, under the name the mark gives. An
 * application that reads the same address with a request of its own reads the same body as before.
 */
@ControllerAdvice
public class ExportFileAdvice implements ResponseBodyAdvice<Object> {

    @Override
    public boolean supports(MethodParameter returnType, Class<? extends HttpMessageConverter<?>> converterType) {
        return returnType.hasMethodAnnotation(ExportFile.class);
    }

    @Override
    public Object beforeBodyWrite(Object body, MethodParameter returnType, MediaType selectedContentType,
                                  Class<? extends HttpMessageConverter<?>> selectedConverterType,
                                  ServerHttpRequest request, ServerHttpResponse response) {
        ExportFile export = returnType.getMethodAnnotation(ExportFile.class);
        if (export != null) {
            response.getHeaders().setContentDisposition(ContentDisposition.attachment()
                    .filename(fileName(export.value(), request))
                    .build());
        }
        return body;
    }

    /** The name with its path variables filled in. What a caller wrote in the path keeps only safe characters */
    private static String fileName(String name, ServerHttpRequest request) {
        if (request instanceof ServletServerHttpRequest servletRequest
                && servletRequest.getServletRequest().getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE)
                        instanceof Map<?, ?> variables) {
            for (Map.Entry<?, ?> variable : variables.entrySet()) {
                String value = String.valueOf(variable.getValue()).replaceAll("[^A-Za-z0-9._-]", "-");
                name = name.replace("{" + variable.getKey() + "}", StringUtils.left(value, 100));
            }
        }
        return name;
    }
}
