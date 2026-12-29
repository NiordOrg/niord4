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
package org.niord.core.mailinglist;

import org.junit.jupiter.api.Test;
import org.niord.core.area.Area;
import org.niord.core.category.Category;
import org.niord.core.chart.Chart;
import org.niord.core.message.Message;
import org.niord.core.message.MessageSeries;
import org.niord.core.promulgation.NavtexMessagePromulgation;
import org.niord.core.promulgation.NavtexTransmitter;
import org.niord.core.promulgation.PromulgationType;
import org.niord.model.message.MainType;
import org.niord.model.message.Status;
import org.niord.model.message.Type;

import javax.script.ScriptException;
import java.util.Date;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Pins the observable behavior of {@link MessageFilter}, the Nashorn-backed message
 * filter evaluator used by mailing-list triggers.
 *
 * <p>{@code MessageFilter.getInstance(expr)} compiles the JavaScript function
 * {@code function matchesMessage(msg) { return <expr>; }} via the standalone Nashorn
 * engine. {@code matches(message)} invokes that function with a read-only view of the supplied
 * {@link Message} bound to {@code msg} and coerces the result to a boolean.
 *
 * <p>Key oracles pinned here:
 * <ul>
 *   <li>A <em>compile-time</em> error (syntactically invalid expression) surfaces as a
 *       checked {@link ScriptException} thrown from {@code getInstance}.</li>
 *   <li>A <em>runtime</em> error inside {@code matches} (e.g. calling a non-existent
 *       method) throws {@link IllegalArgumentException} naming the filter;
 *       reading a property of, or calling a function on, a value that is null (a null
 *       {@code msg}, a missing promulgation) yields {@code false}.</li>
 *   <li>The expression is free to ignore {@code msg} entirely, so a constant-{@code true}
 *       filter matches even a {@code null} message.</li>
 * </ul>
 *
 * <p>Note on boolean coercion: comparisons such as {@code .equals(...)} return a real
 * Java/JS boolean, so they are used (rather than truthy values) to keep the assertions
 * unambiguous about the cast to {@code Boolean} performed in {@code matches}.
 */
public class MessageFilterTest {

    @Test
    public void constantTrueMatchesAnyMessage() throws ScriptException {
        assertTrue(MessageFilter.getInstance("true").matches(new Message()), "Constant 'true' filter must match");
    }

    @Test
    public void constantFalseMatchesNoMessage() throws ScriptException {
        assertFalse(MessageFilter.getInstance("false").matches(new Message()), "Constant 'false' filter must not match");
    }

    @Test
    public void compoundBooleanExpressionEvaluatesToTrue() throws ScriptException {
        assertTrue(MessageFilter.getInstance("1 == 1 && 2 == 2").matches(new Message()),
                "'1 == 1 && 2 == 2' must evaluate true");
    }

    @Test
    public void expressionReadingMessageGetterMatchesWhenValueEquals() throws ScriptException {
        Message m = new Message();
        m.setUid("abc");
        assertTrue(MessageFilter.getInstance("msg.getUid().equals('abc')").matches(m),
                "Filter on msg.getUid().equals('abc') must match a message with uid 'abc'");
    }

    @Test
    public void expressionReadingMessageGetterDoesNotMatchWhenValueDiffers() throws ScriptException {
        Message m = new Message();
        m.setUid("xyz");
        assertFalse(MessageFilter.getInstance("msg.getUid().equals('abc')").matches(m),
                "Filter on msg.getUid().equals('abc') must not match a message with uid 'xyz'");
    }

    @Test
    public void invalidJavaScriptFunctionKeywordThrowsScriptException() {
        try {
            MessageFilter.getInstance("function (((");
            fail("A syntactically invalid expression must throw ScriptException at compile time");
        } catch (ScriptException e) {
            // expected: the wrapped function fails to compile in the Nashorn engine
        }
    }

    @Test
    public void invalidJavaScriptTokensThrowScriptException() {
        try {
            MessageFilter.getInstance("a b c )(");
            fail("Garbage tokens must throw ScriptException at compile time");
        } catch (ScriptException e) {
            // expected
        }
    }

    @Test
    public void runtimeErrorInsideMatchesThrowsNamingTheFilter() throws ScriptException {
        // Compiles fine, but invoking msg.noSuchMethod() throws at runtime: an error, not "no match"
        MessageFilter filter = MessageFilter.getInstance("msg.noSuchMethod()");
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> filter.matches(new Message()),
                "A runtime error inside the filter must surface, not read as no match");
        assertTrue(e.getMessage().contains("msg.noSuchMethod()"), "the error names the filter: " + e.getMessage());
    }

    @Test
    public void nullMessageMatchesWhenExpressionIgnoresMsg() throws ScriptException {
        assertTrue(MessageFilter.getInstance("true").matches(null),
                "A constant filter that ignores msg must match even a null message");
    }

    @Test
    public void nullMessageDoesNotMatchWhenExpressionDereferencesMsg() throws ScriptException {
        // msg is null -> msg.getUid() calls a function on null inside the JS function: no match, as a null
        // promulgation is
        assertFalse(MessageFilter.getInstance("msg.getUid().equals('x')").matches(null),
                "Dereferencing a null msg must yield false");
    }

    @Test
    public void triggerFilterShapesInUseStillEvaluateOnTheSandboxedEngine() throws ScriptException {
        // The shapes the stored mailing-list triggers use: an enum compared with its name, a bean path
        // through a related entity, and a call on a promulgation the message looks up by type.
        Message m = new Message();
        m.setType(Type.COASTAL_WARNING);
        MessageSeries series = new MessageSeries();
        series.setSeriesId("dma-nw");
        m.setMessageSeries(series);
        PromulgationType navtexType = new PromulgationType();
        navtexType.setTypeId("navtex");
        NavtexMessagePromulgation navtex = new NavtexMessagePromulgation();
        navtex.setType(navtexType);
        navtex.setPromulgate(true);
        navtex.getTransmitters().add(new NavtexTransmitter("Baltico"));
        m.getPromulgations().add(navtex);

        assertTrue(MessageFilter.getInstance("msg.type == 'COASTAL_WARNING'").matches(m));
        assertFalse(MessageFilter.getInstance("msg.type == 'LOCAL_WARNING'").matches(m));

        assertTrue(MessageFilter.getInstance("msg.messageSeries.seriesId == 'dma-nw'").matches(m));
        assertFalse(MessageFilter.getInstance("msg.messageSeries.seriesId == 'dma-nm'").matches(m));

        assertTrue(MessageFilter.getInstance(
                "msg.promulgation('navtex').promulgate && msg.promulgation('navtex').useTransmitter('Baltico')")
                .matches(m));
        assertFalse(MessageFilter.getInstance(
                "msg.promulgation('navtex').promulgate && msg.promulgation('navtex').useTransmitter('Rogaland')")
                .matches(m));
    }

    /** A message with every kind of value a filter reads */
    private static Message richMessage() {
        Message m = new Message();
        m.setUid("uid-1");
        m.setShortId("NW-001-26");
        m.setNumber(7);
        m.setMainType(MainType.NW);
        m.setType(Type.COASTAL_WARNING);
        m.setStatus(Status.PUBLISHED);
        m.setPublishDateFrom(new Date(1_000));
        MessageSeries series = new MessageSeries();
        series.setSeriesId("example-nw");
        m.setMessageSeries(series);
        m.createDesc("en").setTitle("A title");
        Area parent = new Area();
        parent.setMrn("urn:mrn:example:parent");
        Area area = new Area();
        area.setMrn("urn:mrn:example:area");
        area.setParent(parent);
        area.createDesc("en").setName("Somewhere");
        m.getAreas().add(area);
        m.setArea(area);
        Category category = new Category();
        category.setMrn("urn:mrn:example:category");
        m.getCategories().add(category);
        m.getCharts().add(new Chart("101", 1301));
        PromulgationType navtexType = new PromulgationType();
        navtexType.setTypeId("navtex");
        NavtexMessagePromulgation navtex = new NavtexMessagePromulgation();
        navtex.setType(navtexType);
        navtex.setPromulgate(true);
        navtex.getTransmitters().add(new NavtexTransmitter("Baltico"));
        m.addPromulgation(navtex);
        return m;
    }

    @Test
    void aFilterReadsTheMessageAsItReadsTheStoredOne() throws ScriptException {
        for (String filter : List.of(
                "msg.uid == 'uid-1' && msg.getUid() == 'uid-1' && msg.uid.equals('uid-1')",
                "msg.shortId.indexOf('NW-') == 0 && msg.number == 7 && msg.number > 6 && msg.number === 7",
                "msg.year == null",
                "msg.mainType == 'NW' && msg.status == 'PUBLISHED' && msg.status.name() == 'PUBLISHED'",
                "msg.type.toString() == 'COASTAL_WARNING' && msg.status.isPublic()",
                "['COASTAL_WARNING', 'LOCAL_WARNING'].indexOf(String(msg.type)) >= 0",
                "msg.publishDateFrom.getTime() == 1000 && msg.publishDateFrom.time < Date.now()",
                "msg.areas.size() == 1 && msg.areas.length == 1 && msg.areas[0].mrn == 'urn:mrn:example:area'",
                "msg.area.parent.mrn == 'urn:mrn:example:parent' && msg.area == msg.areas[0]",
                "msg.areas.get(0).lineageAsList().size() == 2",
                "msg.areas.stream().anyMatch(function(a) { return a.getDesc('en').name == 'Somewhere'; })",
                "msg.categories[0].mrn == 'urn:mrn:example:category' && msg.charts[0].chartNumber == '101'",
                "msg.getDesc('en').title == 'A title' && msg.getDesc('de') == null && !msg.descs.isEmpty()",
                "msg.promulgations[0].type.typeId == 'navtex' && msg.promulgations[0].isPromulgate()",
                "msg.promulgation('navtex').transmitters[0].name == 'Baltico'",
                "msg.promulgation('nav' + 'tex').useTransmitter('BALT' + 'ico')",
                "typeof msg.getUid == 'function' && 'uid' in msg && !('typo' in msg)")) {
            assertTrue(MessageFilter.getInstance(filter).matches(richMessage()), filter);
        }
    }

    /** A country's own type is read by its own names, though the base product does not know them */
    public static class ExampleMessagePromulgation extends NavtexMessagePromulgation {
        public String getChannel() {
            return "16";
        }
    }

    @Test
    void aFilterReadsACountrysOwnPromulgationType() throws ScriptException {
        Message m = new Message();
        PromulgationType type = new PromulgationType();
        type.setTypeId("example");
        ExampleMessagePromulgation promulgation = new ExampleMessagePromulgation();
        promulgation.setType(type);
        m.addPromulgation(promulgation);

        assertTrue(MessageFilter.getInstance("msg.promulgation('example').channel == '16'").matches(m));
    }

    @Test
    void aFilterCannotChangeTheMessage() throws ScriptException {
        for (String filter : List.of(
                "(msg.status = 'DRAFT') != null",
                "msg.setUid('other') == null",
                "msg.messageSeries.setSeriesId('other') == null",
                "(msg.messageSeries.seriesId = 'other') != null",
                "msg.createDesc('da') != null",
                "msg.assignNewUid() != null",
                "msg.areas.clear() == null",
                "msg.areas.remove(0) != null",
                "msg.promulgation('navtex').transmitters.clear() == null",
                "msg.promulgation('navtex').setPromulgate(false) == null",
                "delete msg.uid")) {
            Message m = richMessage();
            MessageFilter messageFilter = MessageFilter.getInstance(filter);
            assertThrows(IllegalArgumentException.class, () -> messageFilter.matches(m), filter);
            assertUnchanged(m, filter);
        }

        // A date is a copy: the script may set its own, and the message keeps the stored one
        Message m = richMessage();
        assertTrue(MessageFilter.getInstance("msg.publishDateFrom.setTime(5) == null").matches(m));
        assertUnchanged(m, "a date");
    }

    private static void assertUnchanged(Message m, String filter) {
        assertEquals("uid-1", m.getUid(), filter);
        assertEquals(Status.PUBLISHED, m.getStatus(), filter);
        assertEquals("example-nw", m.getMessageSeries().getSeriesId(), filter);
        assertEquals(new Date(1_000), m.getPublishDateFrom(), filter);
        assertEquals(1, m.getDescs().size(), filter);
        assertEquals(1, m.getAreas().size(), filter);
        NavtexMessagePromulgation navtex = (NavtexMessagePromulgation) m.promulgation("navtex");
        assertTrue(navtex.isPromulgate(), filter);
        assertEquals(1, navtex.getTransmitters().size(), filter);
    }

    @Test
    void aNameTheMessageDoesNotHaveIsAnErrorThatNamesIt() throws ScriptException {
        for (String filter : List.of("msg.typo == 'x'", "msg.typo != 'x'", "msg.messageSeries.typo == null",
                "msg.promulgation('navtex').typo", "msg.promulgation()")) {
            MessageFilter messageFilter = MessageFilter.getInstance(filter);
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                    () -> messageFilter.matches(richMessage()), filter);
            assertTrue(e.getMessage().contains(filter), e.getMessage());
        }
        MessageFilter misspelt = MessageFilter.getInstance("msg.typo == 'x'");
        assertTrue(assertThrows(IllegalArgumentException.class, () -> misspelt.matches(richMessage())).getMessage()
                .contains("Message has no 'typo'"));
    }

    @Test
    public void filterRunsWithoutJavaAndWithoutProcessOrLoadFunctions() throws ScriptException {
        // The filter is text an administrator enters on a trigger, so it runs on the sandboxed engine.
        // Checked with typeof: calling quit() itself would end the test JVM if the sandbox regressed.
        assertTrue(MessageFilter.getInstance(
                        "typeof Java === 'undefined' && typeof Packages === 'undefined'"
                                + " && typeof quit === 'undefined' && typeof exit === 'undefined'"
                                + " && typeof load === 'undefined' && typeof loadWithNewGlobal === 'undefined'")
                        .matches(new Message()),
                "none of these globals exists in the filter's engine");
    }
}
