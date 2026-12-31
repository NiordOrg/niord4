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

package org.niord.core.schedule;

import org.niord.core.area.Area;
import org.niord.core.message.DateInterval;
import org.niord.core.schedule.vo.FiringPeriodVo;
import org.niord.core.model.VersionedEntity;

import jakarta.persistence.Entity;
import jakarta.persistence.Index;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.NamedQueries;
import jakarta.persistence.NamedQuery;
import jakarta.persistence.Table;
import jakarta.persistence.Temporal;
import jakarta.persistence.TemporalType;
import jakarta.persistence.Transient;
import jakarta.validation.constraints.NotNull;
import java.util.Date;

/**
 * Areas with the type AreaType.FIRING_AREA may have an associated schedule of firing periods
 */
@Entity
@Table(indexes = {
        @Index(name = "firing_period_from_date", columnList="fromDate"),
        @Index(name = "firing_period_to_date", columnList="toDate")
})
@NamedQueries({
        @NamedQuery(name="FiringPeriod.findByArea",
                query = "select distinct fp FROM FiringPeriod fp where fp.area = :area order by fp.fromDate, fp.toDate"),
        @NamedQuery(name="FiringPeriod.findByAreaAndDates",
                query = "select fp FROM FiringPeriod fp where fp.area = :area and fp.fromDate = :fromDate "
                        + " and fp.toDate = :toDate"),
        @NamedQuery(name="FiringPeriod.findLegacyFiringPeriods",
                query = "select distinct fp FROM FiringPeriod fp where fp.legacyId is not null order by fp.fromDate, fp.toDate"),
        // The periods of one day, as the schedule editor lists them. The lower bound is exclusive, so a period that
        // ends at the next day's 00:00 ("until midnight") is listed on its own day only. A period stored with its
        // end at or before its start (an older row the editor made before a save refused one) is read as ending one
        // calendar day later, as the hourly run reads it (FiringExerciseService): it is listed on its start day,
        // where the editor shows it for correction, and on the next day when its end, moved one day on, falls after
        // that day's start. So 22:00 to 02:00 of one day is listed on that day and the next, and 09:00 to 00:00 of
        // one day (stored "until midnight") on its start day only. :prevFromDate is the start of the day before
        // :fromDate in the same zone, so "fp.toDate > :prevFromDate" is "fp.toDate moved one day on > :fromDate"
        @NamedQuery(name="FiringPeriod.findByDateInterval",
                query = "select distinct fp FROM FiringPeriod fp where fp.fromDate <= :toDate "
                        + " and (fp.toDate > :fromDate or (fp.toDate <= fp.fromDate"
                        + "      and (fp.fromDate >= :fromDate or fp.toDate > :prevFromDate))) "
                        + " and fp.area.active in (:active) "
                        + " order by fp.area, fp.fromDate, fp.toDate"),
        @NamedQuery(name="FiringPeriod.findByAreasAndDateInterval",
                query = "select distinct fp FROM FiringPeriod fp where fp.fromDate <= :toDate and fp.toDate >= :fromDate "
                        + " and fp.area in (:areas) "
                        + " order by fp.area, fp.fromDate, fp.toDate")
})
@SuppressWarnings("unused")
public class FiringPeriod extends VersionedEntity<Integer> implements Comparable<FiringPeriod> {

    String legacyId;

    @NotNull
    @ManyToOne
    Area area;

    @NotNull
    @Temporal(TemporalType.TIMESTAMP)
    Date fromDate;

    @NotNull
    @Temporal(TemporalType.TIMESTAMP)
    Date toDate;

    /** Constructor */
    public FiringPeriod() {
    }

    /** Constructor */
    public FiringPeriod(FiringPeriodVo firingPeriod) {
        this(null, firingPeriod);
    }

    /** Constructor */
    public FiringPeriod(Area area, FiringPeriodVo firingPeriod) {
        this.area = area;
        this.setId(firingPeriod.getId());
        this.legacyId = firingPeriod.getLegacyId();
        this.fromDate = firingPeriod.getFromDate();
        this.toDate = firingPeriod.getToDate();
    }

    /**
     * Updates this entity from another
     * @param firingPeriod the firing period to update this from
     */
    public void updateFiringPeriod(FiringPeriod firingPeriod) {
        this.legacyId = firingPeriod.getLegacyId();
        this.fromDate = firingPeriod.getFromDate();
        this.toDate = firingPeriod.getToDate();
    }

    /** Converts this entity to a value object */
    @SuppressWarnings("all")
    public FiringPeriodVo toVo() {
        FiringPeriodVo firingPeriod = new FiringPeriodVo();
        firingPeriod.setId(this.getId());
        firingPeriod.setLegacyId(legacyId);
        firingPeriod.setAreaId(area.getId());
        firingPeriod.setFromDate(fromDate);
        firingPeriod.setToDate(toDate);
        return firingPeriod;
    }

    /** Converts this entity to a message date interval **/
    public DateInterval toDateInterval() {
        DateInterval di = new DateInterval();
        di.setFromDate(fromDate);
        di.setToDate(toDate);
        return di;
    }

    /**
     * Checks if the time interval defined by this firing period has changed
     * @param firingPeriod the firing period to compare with
     * @return if the time interval defined by this firing period has changed
     */
    @Transient
    public boolean hasChanged(FiringPeriod firingPeriod) {
        return fromDate.getTime() !=  firingPeriod.getFromDate().getTime()
                || toDate.getTime() != firingPeriod.getToDate().getTime();
    }

    /** Returns if the firing period is properly defined **/
    public boolean firingPeriodDefined() {
        return area != null && fromDate != null && toDate != null;
    }

    /** Returns if the firing period ends after it starts; only such a period is stored **/
    public boolean endsAfterItStarts() {
        return fromDate != null && toDate != null && toDate.after(fromDate);
    }

    /** {@inheritDoc} **/
    @Override
    @SuppressWarnings("all")
    public int compareTo(FiringPeriod di) {
        int result = fromDate.compareTo(di.fromDate);
        if (result == 0) {
            result = toDate.compareTo(di.toDate);
        }
        return result;
    }

    /*************************/
    /** Getters and Setters **/
    /*************************/

    public String getLegacyId() {
        return legacyId;
    }

    public void setLegacyId(String legacyId) {
        this.legacyId = legacyId;
    }

    public Area getArea() {
        return area;
    }

    public void setArea(Area area) {
        this.area = area;
    }

    public Date getFromDate() {
        return fromDate;
    }

    public void setFromDate(Date fromDate) {
        this.fromDate = fromDate;
    }

    public Date getToDate() {
        return toDate;
    }

    public void setToDate(Date toDate) {
        this.toDate = toDate;
    }

}
