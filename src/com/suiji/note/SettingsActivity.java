package com.suiji.note;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;

/**
 * 桌面快捷方式「设置」的入口。
 *
 * 这里**不是**设置界面本身：设置面板是 MainActivity 里的一层 View（SettingsPanel）。
 * 本 Activity 用 Theme.NoDisplay，不创建任何窗口，只把主界面叫到前台并带上
 * open_settings 标记，然后立刻结束。
 *
 * 为什么绕这一道：静态快捷方式的 targetClass 必须是一个真实存在的 Activity，
 * 但绝不能让设置占用第二个窗口/第二个 task —— 那会把主界面推到后台并留下
 * 任务快照，透明窗口的快照被系统填白，就是「进过设置就白屏」的根因。
 */
public class SettingsActivity extends Activity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        try {
            startActivity(new Intent(this, MainActivity.class)
                    .putExtra(MainActivity.EXTRA_OPEN_SETTINGS, true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                            | Intent.FLAG_ACTIVITY_CLEAR_TOP
                            | Intent.FLAG_ACTIVITY_SINGLE_TOP));
        } catch (Throwable ignored) {
        }
        finish();
    }
}
