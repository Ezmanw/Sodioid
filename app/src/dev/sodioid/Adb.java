package dev.sodioid;

import android.os.ParcelFileDescriptor;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/** A small adb client that runs shell commands in the guest over the private channel. */
final class Adb {
    private static final int CNXN = 0x4e584e43, OPEN = 0x4e45504f, OKAY = 0x59414b4f,
            CLSE = 0x45534c43, WRTE = 0x45545257;
    private static final int PORT = 5555, MAX = 256 * 1024;
    private static Adb current;

    private final ParcelFileDescriptor fd;
    private final OutputStream out;
    private final Map<Integer, Stream> streams = new HashMap<>();
    private int nextId = 1;
    private int maxData = 4096;
    private boolean connected, dead;

    /** The live connection, made if needed. */
    static synchronized Adb get() throws IOException {
        if (current != null && !current.isDead()) return current;
        current = new Adb();
        return current;
    }

    /** Runs a command and returns its output (stdout and stderr). */
    static String shell(String command) throws IOException {
        try (Stream s = get().exec(command + " 2>&1")) {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            for (int n; (n = s.in.read(buf)) > 0; ) b.write(buf, 0, n);
            return b.toString("UTF-8").trim();
        }
    }

    /** A path or word as one shell argument. */
    static String quote(String s) { return "'" + s.replace("'", "'\\''") + "'"; }

    private Adb() throws IOException {
        int raw = Gpu.nativeVsockConnect(PORT);
        if (raw < 0) throw new IOException("the VM isn't up");
        fd = ParcelFileDescriptor.adoptFd(raw);
        out = new ParcelFileDescriptor.AutoCloseOutputStream(fd);
        send(CNXN, 0x01000001, MAX, "host::\0".getBytes(StandardCharsets.UTF_8), 7);
        Thread t = new Thread(this::readLoop, "adb-reader");
        t.setDaemon(true);
        t.start();
        synchronized (this) {
            long end = System.currentTimeMillis() + 10000;
            while (!connected && !dead) {
                long left = end - System.currentTimeMillis();
                if (left <= 0) break;
                waitQuietly(left);
            }
            if (!connected) {
                kill();
                throw new IOException("Android in the VM isn't answering yet");
            }
        }
    }

    private synchronized boolean isDead() { return dead; }

    private void waitQuietly(long ms) throws IOException {
        try { wait(ms); } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted");
        }
    }

    private synchronized void kill() {
        if (dead) return;
        dead = true;
        streams.clear();
        try { fd.close(); } catch (IOException ignored) { }
        notifyAll();
    }

    private void send(int cmd, int a0, int a1, byte[] data, int len) throws IOException {
        ByteBuffer b = ByteBuffer.allocate(24 + len).order(ByteOrder.LITTLE_ENDIAN);
        int sum = 0;
        for (int i = 0; i < len; i++) sum += data[i] & 0xff;
        b.putInt(cmd).putInt(a0).putInt(a1).putInt(len).putInt(sum).putInt(~cmd);
        if (len > 0) b.put(data, 0, len);
        synchronized (out) { out.write(b.array()); }
    }

    private void readLoop() {
        try (DataInputStream in = new DataInputStream(new ParcelFileDescriptor.AutoCloseInputStream(fd.dup()))) {
            byte[] head = new byte[24];
            for (;;) {
                in.readFully(head);
                ByteBuffer h = ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN);
                int cmd = h.getInt(), a0 = h.getInt(), a1 = h.getInt(), len = h.getInt();
                if (len < 0 || len > 4 * MAX) throw new IOException("bad adb packet");
                byte[] data = new byte[len];
                in.readFully(data);
                synchronized (this) {
                    if (cmd == CNXN) {
                        maxData = Math.min(MAX, a1);
                        connected = true;
                    } else {
                        Stream s = streams.get(a1);
                        if (s == null) {
                            if (cmd == WRTE) send(CLSE, 0, a0, null, 0);
                        } else if (cmd == OKAY) {
                            s.remote = a0;
                            s.canWrite = true;
                        } else if (cmd == WRTE) {
                            s.pending = data;
                            s.pos = 0;
                        } else if (cmd == CLSE) {
                            s.closed = true;
                            streams.remove(a1);
                        }
                    }
                    notifyAll();
                }
            }
        } catch (IOException e) {
            kill();
        }
    }

    /** Starts a command; its standard input and output are the stream's. */
    Stream exec(String command) throws IOException {
        Stream s = new Stream();
        byte[] name = ("exec:" + command + "\0").getBytes(StandardCharsets.UTF_8);
        synchronized (this) {
            s.id = nextId++;
            streams.put(s.id, s);
            send(OPEN, s.id, 0, name, name.length);
            while (s.remote == 0 && !s.closed && !dead) waitQuietly(0);
            if (s.remote == 0) throw new IOException("the VM refused the command");
        }
        return s;
    }

    final class Stream implements AutoCloseable {
        private int id, remote, pos;
        private boolean canWrite, closed;
        private byte[] pending;

        final InputStream in = new InputStream() {
            @Override public int read() throws IOException {
                byte[] b = new byte[1];
                return read(b, 0, 1) < 0 ? -1 : b[0] & 0xff;
            }
            @Override public int read(byte[] b, int off, int len) throws IOException {
                synchronized (Adb.this) {
                    for (;;) {
                        if (pending != null && pos < pending.length) break;
                        if (pending != null) {      // consumed: ask for more
                            pending = null;
                            if (!closed && !dead) send(OKAY, id, remote, null, 0);
                        }
                        if (closed) return -1;
                        if (dead) throw new IOException("the VM went away");
                        waitQuietly(0);
                    }
                    int n = Math.min(len, pending.length - pos);
                    System.arraycopy(pending, pos, b, off, n);
                    pos += n;
                    return n;
                }
            }
        };

        void write(byte[] data, int len) throws IOException {
            for (int off = 0; off < len; ) {
                int n = Math.min(len - off, maxData);
                synchronized (Adb.this) {
                    while (!canWrite && !closed && !dead) waitQuietly(0);
                    if (closed || dead) throw new IOException("the VM closed the stream");
                    canWrite = false;
                }
                send(WRTE, id, remote, java.util.Arrays.copyOfRange(data, off, off + n), n);
                off += n;
            }
        }

        /** Waits until everything written has been taken. */
        void drain() throws IOException {
            synchronized (Adb.this) {
                while (!canWrite && !closed && !dead) waitQuietly(0);
            }
        }

        @Override public void close() throws IOException {
            synchronized (Adb.this) {
                if (closed || dead) return;
                closed = true;
                streams.remove(id);
                send(CLSE, id, remote, null, 0);
            }
        }
    }
}
