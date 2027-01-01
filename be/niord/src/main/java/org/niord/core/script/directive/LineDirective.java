/*
 * Copyright 2017 Danish Maritime Authority.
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

package org.niord.core.script.directive;

import freemarker.core.Environment;
import freemarker.template.SimpleNumber;
import freemarker.template.SimpleScalar;
import freemarker.template.TemplateDirectiveBody;
import freemarker.template.TemplateDirectiveModel;
import freemarker.template.TemplateException;
import freemarker.template.TemplateModel;
import freemarker.template.TemplateModelException;
import org.niord.core.util.TextUtils;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.StringWriter;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Freemarker directive for controlling line flow
 * <p>
 * The text becomes one line. The content of a {@code <pre>} element is the exception: its line breaks and spaces are
 * what its author laid it out with, so they stay, except in NAVTEX text and in text wrapped to a {@code maxLength},
 * which have lines of their own.
 */
@SuppressWarnings("unused")
public class LineDirective implements TemplateDirectiveModel {

    private static final String PARAM_MAX_LENGTH    = "maxLength";
    private static final String PARAM_CASE          = "case";
    private static final String PARAM_FORMAT        = "format";

    /** A whole {@code <pre>} element, up to the first end tag */
    private static final Pattern PRE_ELEMENT = Pattern.compile("(?is)<pre(?:\\s[^>]*)?>.*?</pre\\s*>");

    /**
     * {@inheritDoc}
     */
    @Override
    public void execute(Environment env,
                        Map params, TemplateModel[] loopVars,
                        TemplateDirectiveBody body)
            throws TemplateException, IOException {

        SimpleNumber maxLengthModel = (SimpleNumber) params.get(PARAM_MAX_LENGTH);
        int maxLength = (maxLengthModel == null) ? -1 : maxLengthModel.getAsNumber().intValue();

        SimpleScalar caseModel = (SimpleScalar) params.get(PARAM_CASE);
        boolean lowerCase = (caseModel != null && "lower".equalsIgnoreCase(caseModel.getAsString()));
        boolean upperCase = (caseModel != null && "upper".equalsIgnoreCase(caseModel.getAsString()));

        boolean navtex = false;
        SimpleScalar formatModel = (SimpleScalar) params.get(PARAM_FORMAT);
        if (formatModel != null && "navtex".equalsIgnoreCase(formatModel.getAsString())) {
            navtex = true;
            upperCase = true;
            lowerCase = false;
            maxLength = 40;
        }

        // -1 means no limit; any other length below 1 cannot be wrapped to. Checked after the format,
        // which sets a length of its own over the one given
        if (maxLength < 1 && maxLength != -1) {
            throw new TemplateModelException("maxLength must be at least 1, was " + maxLength);
        }

        // If there is non-empty nested content:
        if (body != null) {
            // Executes the nested body.
            StringWriter bodyWriter = new StringWriter();
            body.render(bodyWriter);

            // Process the result
            String s = bodyWriter.toString();

            // Remove certain NAVTEX words
            if (navtex) {
                s = s.replaceAll("(?i)\\s+the\\s+", " ");
            }

            s = (maxLength == -1 ? toOneLineOutsidePre(s) : toOneLine(s)).trim();

            if (upperCase) {
                s = s.toUpperCase();
            } else if (lowerCase) {
                s = s.toLowerCase();
            }

            if (maxLength != -1) {
                s = TextUtils.maxLineLength(s, maxLength);
            }

            if (!s.endsWith("\n")) {
                s = s + "\n";
            }

            // Write the result
            BufferedWriter out = new BufferedWriter(env.getOut());
            out.write(s);
            out.flush();
        } else {
            throw new TemplateModelException("missing body");
        }
    }

    /** Makes the text one line, with single spaces and none before a comma or a period */
    private static String toOneLine(String s) {
        return s.replaceAll("\\s+", " ")
                .replace(" ,", ",")
                .replace(" .", ".");
    }

    /** Makes the text one line, but keeps every {@code <pre>} element as it is written */
    private static String toOneLineOutsidePre(String s) {
        StringBuilder result = new StringBuilder();
        Matcher pre = PRE_ELEMENT.matcher(s);
        int end = 0;
        while (pre.find()) {
            result.append(toOneLine(s.substring(end, pre.start()))).append(pre.group());
            end = pre.end();
        }
        return result.append(toOneLine(s.substring(end))).toString();
    }
}
