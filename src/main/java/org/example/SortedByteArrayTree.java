package org.example;

import java.util.concurrent.locks.ReentrantLock;

public final class SortedByteArrayTree {

    private static final int MAX_KEYS = 32;


    private abstract static class Node {
        final ReentrantLock lock = new ReentrantLock();
        int keyCount;
        byte[][] keys = new byte[MAX_KEYS][];
        abstract boolean isLeaf();
    }

    private static final class Internal extends Node {
        Node[] children = new Node[MAX_KEYS + 1];
        @Override boolean isLeaf() { return false; }
    }

    private static final class Leaf extends Node {
        byte[][] values = new byte[MAX_KEYS][];
        Leaf next;
        @Override boolean isLeaf() { return true; }
    }


    private volatile Node root = new Leaf();
    private final Object rootMutex = new Object();

    public void put(byte[] key, byte[] value) {
        if (key == null || value == null) throw new IllegalArgumentException("key/value must not be null");
        final byte[] k = copyOf(key);
        final byte[] v = copyOf(value);

        Node r = root;
        r.lock.lock();
        try {

            if (r.keyCount == MAX_KEYS) {
                Internal newRoot = new Internal();
                newRoot.children[0] = r;

                splitChild(newRoot, 0, r);
                synchronized (rootMutex) {
                    root = newRoot;
                }

                Node next = chooseChild(newRoot, k);
                next.lock.lock();
                r.lock.unlock();
                insertNonFull(newRoot, next, k, v);
                return;
            }

            insertNonFull(null, r, k, v);
        } finally {

            if (r.lock.isHeldByCurrentThread()) r.lock.unlock();
        }
    }


    public byte[] get(byte[] key) {
        if (key == null) throw new IllegalArgumentException("key must not be null");
        Node n = root;
        n.lock.lock();
        Node parent = null;
        try {
            while (!n.isLeaf()) {
                Internal in = (Internal) n;
                int idx = lowerBound(in.keys, in.keyCount, key);
                Node child = in.children[idx];
                child.lock.lock();
                if (parent != null) parent.lock.unlock();
                parent = n;
                n = child;
            }

            Leaf lf = (Leaf) n;
            int i = lowerBound(lf.keys, lf.keyCount, key);
            if (i < lf.keyCount && compareUnsignedLex(lf.keys[i], key) == 0) {
                return copyOf(lf.values[i]);
            }
            return null;
        } finally {
            if (n.lock.isHeldByCurrentThread()) n.lock.unlock();
            if (parent != null && parent.lock.isHeldByCurrentThread()) parent.lock.unlock();
        }
    }

    private void insertNonFull(Node parent, Node n, byte[] key, byte[] value) {
        try {
            if (n.isLeaf()) {
                Leaf lf = (Leaf) n;
                int idx = lowerBound(lf.keys, lf.keyCount, key);
                if (idx < lf.keyCount && compareUnsignedLex(lf.keys[idx], key) == 0) {
                    lf.values[idx] = value;
                    return;
                }

                shiftRightKV(lf.keys, lf.values, idx, lf.keyCount);
                lf.keys[idx] = key;
                lf.values[idx] = value;
                lf.keyCount++;
                return;
            } else {
                Internal in = (Internal) n;
                int idx = lowerBound(in.keys, in.keyCount, key);
                Node child = in.children[idx];
                child.lock.lock();
                try {
                    if (child.keyCount == MAX_KEYS) {

                        splitChild(in, idx, child);

                        if (idx < in.keyCount && compareUnsignedLex(key, in.keys[idx]) >= 0) {

                            Node right = in.children[idx + 1];
                            right.lock.lock();
                            child.lock.unlock();
                            child = right;
                            idx = idx + 1;
                        }
                    }

                    Node parentNext = n;

                    insertNonFull(in, child, key, value);
                    return;
                } finally {

                    if (child.lock.isHeldByCurrentThread()) child.lock.unlock();
                }
            }
        } finally {

            if (n.lock.isHeldByCurrentThread()) n.lock.unlock();
        }
    }


    private void splitChild(Internal parent, int childIdx, Node child) {
        if (child.isLeaf()) {
            Leaf left = (Leaf) child;
            Leaf right = new Leaf();

            int mid = left.keyCount / 2;
            int rightCount = left.keyCount - mid;

            for (int i = 0; i < rightCount; i++) {
                right.keys[i] = left.keys[mid + i];
                right.values[i] = left.values[mid + i];
                left.keys[mid + i] = null;
                left.values[mid + i] = null;
            }
            right.keyCount = rightCount;
            left.keyCount = mid;

            right.next = left.next;
            left.next = right;

            byte[] sep = copyOf(right.keys[0]);

            insertIntoInternal(parent, childIdx, sep, left, right);
        } else {
            Internal left = (Internal) child;
            Internal right = new Internal();

            int mid = left.keyCount / 2;

            byte[] sep = left.keys[mid];


            int rKeys = left.keyCount - mid - 1;
            for (int i = 0; i < rKeys; i++) {
                right.keys[i] = left.keys[mid + 1 + i];
                left.keys[mid + 1 + i] = null;
            }
            for (int i = 0; i < rKeys + 1; i++) {
                right.children[i] = left.children[mid + 1 + i];
                left.children[mid + 1 + i] = null;
            }
            right.keyCount = rKeys;

            left.keys[mid] = null;
            for (int i = mid + 1; i <= left.keyCount; i++) {
                left.children[i] = null;
            }
            left.keyCount = mid;

            insertIntoInternal(parent, childIdx, copyOf(sep), left, right);
        }
    }


    private void insertIntoInternal(Internal parent, int at, byte[] sep, Node left, Node right) {

        for (int i = parent.keyCount; i > at; i--) {
            parent.keys[i] = parent.keys[i - 1];
        }
        for (int i = parent.keyCount + 1; i > at + 1; i--) {
            parent.children[i] = parent.children[i - 1];
        }
        parent.keys[at] = sep;
        parent.children[at] = left;
        parent.children[at + 1] = right;
        parent.keyCount++;
    }

    private Node chooseChild(Internal in, byte[] key) {
        int idx = lowerBound(in.keys, in.keyCount, key);
        return in.children[idx];
    }


    private static int compareUnsignedLex(byte[] a, byte[] b) {
        int len = a.length < b.length ? a.length : b.length;
        for (int i = 0; i < len; i++) {
            int ai = a[i] & 0xFF, bi = b[i] & 0xFF;
            if (ai != bi) return ai < bi ? -1 : 1;
        }
        if (a.length == b.length) return 0;
        return a.length < b.length ? -1 : 1;
    }


    private static int lowerBound(byte[][] keys, int n, byte[] key) {
        int lo = 0, hi = n;
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            int c = compareUnsignedLex(keys[mid], key);
            if (c < 0) lo = mid + 1; else hi = mid;
        }
        return lo;
    }

    private static void shiftRightKV(byte[][] keys, byte[][] vals, int from, int n) {
        for (int i = n; i > from; i--) {
            keys[i] = keys[i - 1];
            vals[i] = vals[i - 1];
        }
    }

    private static byte[] copyOf(byte[] src) {
        byte[] dst = new byte[src.length];
        for (int i = 0; i < src.length; i++) dst[i] = src[i];
        return dst;
    }
}


 final class Test {

    static byte[] ba(int... unsignedBytes) {
        byte[] b = new byte[unsignedBytes.length];
        for (int i = 0; i < unsignedBytes.length; i++) b[i] = (byte)(unsignedBytes[i] & 0xFF);
        return b;
    }
    static byte[] rep(byte v, int len) {
        byte[] b = new byte[len];
        for (int i = 0; i < len; i++) b[i] = v;
        return b;
    }
    static boolean eq(byte[] a, byte[] b) {
        if (a == b) return true;
        if (a == null || b == null || a.length != b.length) return false;
        for (int i = 0; i < a.length; i++) if (a[i] != b[i]) return false;
        return true;
    }

    static void check(boolean cond, String msg) {
        if (!cond) {
            System.err.println("FAIL: " + msg);
            System.exit(1);
        }
    }

    public static void main(String[] args) throws Exception {
        SortedByteArrayTree t = new SortedByteArrayTree();


        byte[] k1 = ba(0x01, 0x02, 0x03);
        byte[] v1 = rep((byte)0xA1, 4);
        t.put(k1, v1);
        byte[] g1 = t.get(k1);
        check(eq(g1, v1), "basic get returns inserted value");


        byte[] miss = t.get(ba(0x01, 0x02, 0x04));
        check(miss == null, "missing key returns null");


        byte[] v1b = rep((byte)0xB2, 4);
        t.put(k1, v1b);
        byte[] g1b = t.get(k1);
        check(eq(g1b, v1b), "put on existing key replaces value");


        byte[] kLow = ba(0x00);
        byte[] kHigh = ba(0xFF);
        t.put(kLow, rep((byte)0x11, 2));
        t.put(kHigh, rep((byte)0x22, 2));
        check(eq(t.get(kLow), rep((byte)0x11, 2)), "low key retrievable");
        check(eq(t.get(kHigh), rep((byte)0x22, 2)), "high key retrievable");


        byte[] kShort = ba(0x01, 0x02);
        byte[] kLong  = ba(0x01, 0x02, 0x00);
        t.put(kShort, rep((byte)0x33, 3));
        t.put(kLong , rep((byte)0x44, 3));
        check(eq(t.get(kShort), rep((byte)0x33, 3)), "short key retrievable");
        check(eq(t.get(kLong ), rep((byte)0x44, 3)), "long  key retrievable");


        for (int i = 0; i < 100; i++) {

            t.put(ba(0x02, i & 0xFF, 0xAA), rep((byte) (i & 0x7F), 8));
        }

        check(eq(t.get(ba(0x02, 0x00, 0xAA)), rep((byte)0x00, 8)), "post-split key #0");
        check(eq(t.get(ba(0x02, 0x1F, 0xAA)), rep((byte)0x1F, 8)), "post-split key #31");
        check(eq(t.get(ba(0x02, 0x63, 0xAA)), rep((byte)0x63, 8)), "post-split key #99");

        byte[] keyMut = ba(0x03, 0x03, 0x03);
        byte[] valMut = rep((byte)0x55, 5);
        t.put(keyMut, valMut);
        keyMut[0] = 0x00;
        valMut[0] = (byte)0x99;
        byte[] gv = t.get(ba(0x03, 0x03, 0x03));
        check(eq(gv, rep((byte)0x55, 5)), "defensive copy on put (value)");


        final byte[][] keys = new byte[64][];
        for (int i = 0; i < keys.length; i++) keys[i] = ba(0x04, i & 0xFF);
        for (byte[] k : keys) t.put(k, rep((byte)0x01, 16));

        Thread[] th = new Thread[4];
        for (int ti = 0; ti < th.length; ti++) {
            final int tid = ti;
            th[ti] = new Thread(() -> {
                for (int it = 0; it < 20_000; it++) {
                    int idx = (it + (tid * 13)) & 63;
                    if ((it & 7) != 0) {
                        t.get(keys[idx]);
                    } else {
                        byte[] vv = rep((byte)(0x10 + tid), 16);
                        t.put(keys[idx], vv);
                    }
                }
            }, "T"+ti);
            th[ti].start();
        }
        for (Thread tt : th) tt.join();


        for (int i = 0; i < keys.length; i++) {
            byte[] got = t.get(keys[i]);
            check(got != null && got.length == 16, "concurrent get non-null length=16 for key idx " + i);
        }


        System.out.println("ALL TESTS PASSED");
    }
}