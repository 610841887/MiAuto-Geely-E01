package com.share.connect.ble;

import android.view.MotionEvent;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public final class CarLinkTouchSelfTest {
    private static final class Receiver implements E01CarLinkTouch.Sender {
        String session = "first";
        final List<String> sent = new ArrayList<>();

        @Override public String getSessionID() {
            return session;
        }

        @Override public boolean sendTouchForSession(
                int action, int count, int[] ids, int[] x, int[] y, String sessionId) {
            sent.add(sessionId + ":" + action + ":" + x[0]);
            return true;
        }
    }

    public static void main(String[] args) {
        ArrayDeque<Runnable> tasks = new ArrayDeque<>();
        E01CarLinkTouch queue = new E01CarLinkTouch(tasks::addLast);
        Receiver phone = new Receiver();
        int pointerDown = MotionEvent.ACTION_POINTER_DOWN | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT);
        int pointerUp = MotionEvent.ACTION_POINTER_UP | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT);

        add(queue, phone, MotionEvent.ACTION_DOWN, 0);
        for (int x = 1; x < 500; x++) add(queue, phone, MotionEvent.ACTION_MOVE, x);
        add(queue, phone, pointerDown, 500);
        add(queue, phone, MotionEvent.ACTION_MOVE, 501);
        add(queue, phone, MotionEvent.ACTION_MOVE, 502);
        add(queue, phone, pointerUp, 503);
        add(queue, phone, MotionEvent.ACTION_UP, 504);
        if (tasks.size() != 1) throw new AssertionError("Expected one scheduled drain");
        tasks.removeFirst().run();
        List<String> expected = Arrays.asList(
                "first:0:0", "first:2:499", "first:" + pointerDown + ":500",
                "first:2:502", "first:" + pointerUp + ":503", "first:1:504");
        if (!phone.sent.equals(expected)) throw new AssertionError(phone.sent);

        phone.sent.clear();
        add(queue, phone, MotionEvent.ACTION_MOVE, 505);
        phone.session = "second";
        add(queue, phone, MotionEvent.ACTION_DOWN, 0);
        tasks.removeFirst().run();
        if (!phone.sent.equals(Arrays.asList("second:0:0"))) throw new AssertionError(phone.sent);

        phone.sent.clear();
        add(queue, phone, MotionEvent.ACTION_MOVE, 506);
        queue.clear();
        add(queue, phone, MotionEvent.ACTION_CANCEL, 507);
        tasks.removeFirst().run();
        if (!phone.sent.equals(Arrays.asList("second:3:507"))) throw new AssertionError(phone.sent);
        System.out.println("CarLink touch coalescing, pointer ordering and session reset passed.");
    }

    private static void add(E01CarLinkTouch queue, Receiver phone, int action, int x) {
        if (!queue.offer(phone, action, 1, new int[]{0}, new int[]{x}, new int[]{0})) {
            throw new AssertionError("Rejected touch " + action);
        }
    }
}
