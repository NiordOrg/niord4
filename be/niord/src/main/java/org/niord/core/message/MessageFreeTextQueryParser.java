/*
 * Copyright 2026 Danish Maritime Authority.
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
package org.niord.core.message;

import org.apache.lucene.analysis.Analyzer;
import org.apache.lucene.queryparser.classic.ParseException;
import org.apache.lucene.queryparser.complexPhrase.ComplexPhraseQueryParser;
import org.apache.lucene.search.Query;

/**
 * The query syntax of the message text filter: Lucene's, without the two forms that ordinary text falls into. A word
 * with a colon after it ("NW:012") would name an index field, and the text between two slashes ("A/1 B/1") would be a
 * regular expression; the filter offers neither, and their words would silently not be searched. Such a text throws an
 * {@link IllegalArgumentException} here, and {@link MessageLuceneIndex} searches it as plain words.
 */
class MessageFreeTextQueryParser extends ComplexPhraseQueryParser {

    private final String searchField;

    MessageFreeTextQueryParser(String searchField, Analyzer analyzer) {
        super(searchField, analyzer);
        this.searchField = searchField;
    }

    // Unchecked, since the phrase form of getFieldQuery declares no ParseException
    private void requireSearchField(String field) {
        if (!searchField.equals(field)) {
            throw new IllegalArgumentException("The text names an index field");
        }
    }

    @Override
    protected Query getFieldQuery(String field, String queryText, boolean quoted) throws ParseException {
        requireSearchField(field);
        return super.getFieldQuery(field, queryText, quoted);
    }

    @Override
    protected Query getFieldQuery(String field, String queryText, int slop) {
        requireSearchField(field);
        return super.getFieldQuery(field, queryText, slop);
    }

    @Override
    protected Query getWildcardQuery(String field, String termStr) throws ParseException {
        requireSearchField(field);
        return super.getWildcardQuery(field, termStr);
    }

    @Override
    protected Query getPrefixQuery(String field, String termStr) throws ParseException {
        requireSearchField(field);
        return super.getPrefixQuery(field, termStr);
    }

    @Override
    protected Query getFuzzyQuery(String field, String termStr, float minSimilarity) throws ParseException {
        requireSearchField(field);
        return super.getFuzzyQuery(field, termStr, minSimilarity);
    }

    @Override
    protected Query getRangeQuery(String field, String part1, String part2, boolean startInclusive,
                                  boolean endInclusive) throws ParseException {
        requireSearchField(field);
        return super.getRangeQuery(field, part1, part2, startInclusive, endInclusive);
    }

    @Override
    protected Query getRegexpQuery(String field, String termStr) {
        throw new IllegalArgumentException("The text holds a regular expression");
    }
}
