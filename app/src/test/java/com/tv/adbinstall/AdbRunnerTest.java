package com.tv.adbinstall;

import org.junit.Test;

import java.io.File;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** adb 命令行拼装、devices 输出解析、ELF 判定（纯 JVM）。 */
public class AdbRunnerTest {

    @Test
    public void commandLinePutsServerPortFirst() {
        List<String> command = AdbRunner.commandLine("/data/app/adb", "connect", "192.168.1.5:5555");
        assertEquals(Arrays.asList("/data/app/adb", "-P", "5039", "connect", "192.168.1.5:5555"), command);
        assertEquals("5039", command.get(2));
    }

    @Test
    public void devicesOutputRecognizesReadyTarget() {
        String output = "List of devices attached\n192.168.1.5:5555\tdevice\n\n";
        assertTrue(AdbRunner.isReady(output, "192.168.1.5:5555"));
        // 有的 adb 版本输出空格而不是制表符
        assertTrue(AdbRunner.isReady("127.0.0.1:5555 device", "127.0.0.1:5555"));
        assertFalse(AdbRunner.isReady(output, "192.168.1.6:5555"));
        assertFalse(AdbRunner.isReady("192.168.1.5:5555\toffline", "192.168.1.5:5555"));
        assertFalse(AdbRunner.isReady(null, "x"));
        assertFalse(AdbRunner.isReady(output, null));
    }

    @Test
    public void elfDetection() throws Exception {
        File elf = File.createTempFile("fake-adb", ".bin");
        Files.write(elf.toPath(), new byte[]{0x7F, 'E', 'L', 'F', 0, 0, 0, 0});
        assertTrue(AdbRunner.isElf(elf));

        File text = File.createTempFile("not-adb", ".txt");
        Files.write(text.toPath(), "#!/bin/sh".getBytes());
        assertFalse(AdbRunner.isElf(text));

        File shortFile = File.createTempFile("short", ".bin");
        Files.write(shortFile.toPath(), new byte[]{0x7F});
        assertFalse(AdbRunner.isElf(shortFile));

        assertFalse(AdbRunner.isElf(new File("/definitely/not/here")));
    }

    @Test
    public void copyStreamCopiesAllBytes() throws Exception {
        byte[] data = new byte[300000];
        for (int i = 0; i < data.length; i++) {
            data[i] = (byte) (i % 256);
        }
        File source = File.createTempFile("src", ".bin");
        Files.write(source.toPath(), data);
        File target = File.createTempFile("dst", ".bin");
        try (java.io.InputStream in = Files.newInputStream(source.toPath())) {
            AdbRunner.copyStream(in, target);
        }
        byte[] copied = Files.readAllBytes(target.toPath());
        assertEquals(data.length, copied.length);
        for (int i = 0; i < data.length; i++) {
            if (data[i] != copied[i]) {
                throw new AssertionError("字节不一致 @" + i);
            }
        }
    }
}
