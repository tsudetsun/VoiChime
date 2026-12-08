package com.tsudetsun.voichime;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

import java.util.Calendar;

public class ChimeSchedulerTest {

    private static long at(int day, int hour, int minute, int second, int millis) {
        Calendar cal = Calendar.getInstance();
        cal.clear();
        cal.set(2026, Calendar.JANUARY, day, hour, minute, second);
        cal.set(Calendar.MILLISECOND, millis);
        return cal.getTimeInMillis();
    }

    @Test
    public void beepEnabled_beforeLead_returnsCurrentSlot() {
        long now = at(1, 10, 29, 55, 0);
        assertEquals(at(1, 10, 30, 0, 0), ChimeScheduler.nextTargetTime(now, 30, 4000));
    }

    @Test
    public void beepEnabled_atLead_returnsNextSlot() {
        // 10:29:56 のアラームを処理した直後は次の 11:00 を予約する
        long now = at(1, 10, 29, 56, 0);
        assertEquals(at(1, 11, 0, 0, 0), ChimeScheduler.nextTargetTime(now, 30, 4000));
    }

    @Test
    public void beepDisabled_exactlyOnSlot_returnsNextSlot() {
        long now = at(1, 10, 30, 0, 0);
        assertEquals(at(1, 11, 0, 0, 0), ChimeScheduler.nextTargetTime(now, 30, 0));
    }

    @Test
    public void beepDisabled_justBeforeSlot_returnsSlot() {
        long now = at(1, 10, 29, 59, 999);
        assertEquals(at(1, 10, 30, 0, 0), ChimeScheduler.nextTargetTime(now, 30, 0));
    }

    @Test
    public void interval10_crossesHour() {
        long now = at(1, 10, 51, 0, 0);
        assertEquals(at(1, 11, 0, 0, 0), ChimeScheduler.nextTargetTime(now, 10, 4000));
    }

    @Test
    public void interval15() {
        long now = at(1, 10, 44, 0, 0);
        assertEquals(at(1, 10, 45, 0, 0), ChimeScheduler.nextTargetTime(now, 15, 0));
    }

    @Test
    public void interval60_crossesDay() {
        long now = at(1, 23, 59, 57, 0);
        assertEquals(at(2, 1, 0, 0, 0), ChimeScheduler.nextTargetTime(now, 60, 4000));
    }

    @Test
    public void invalidInterval_fallsBackTo30() {
        long now = at(1, 10, 1, 0, 0);
        assertEquals(at(1, 10, 30, 0, 0), ChimeScheduler.nextTargetTime(now, 0, 0));
    }
}
