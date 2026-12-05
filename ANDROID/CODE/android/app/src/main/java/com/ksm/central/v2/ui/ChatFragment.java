package com.ksm.central.v2.ui;

import android.graphics.Typeface;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;

import com.ksm.central.v2.KsmApp;
import com.ksm.central.v2.R;
import com.ksm.central.v2.core.ChatSession;

import java.util.Map;

/**
 * Phase A9: the chat screen. Draws what {@link ChatSession} (tested in core/) holds and passes SEND and CLEAR to it; the session lives in
 * {@link KsmApp}, so the conversation survives leaving the tab. While a message runs, SEND and the text box are off (the busy guard).
 */
public class ChatFragment extends Fragment implements ChatSession.Listener {
    private LinearLayout list;
    private ScrollView scroll;
    private EditText entry;
    private Button send;
    private TextView note;
    private int shown;

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle state) {
        View v = inflater.inflate(R.layout.fragment_chat, container, false);
        list = v.findViewById(R.id.chatList);
        scroll = v.findViewById(R.id.chatScroll);
        entry = v.findViewById(R.id.chatEntry);
        send = v.findViewById(R.id.chatSend);
        note = v.findViewById(R.id.chatNote);
        send.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                sendNow();
            }
        });
        v.findViewById(R.id.chatClear).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                ChatSession s = KsmApp.get().chat;
                if (s != null) {
                    s.clear();
                }
            }
        });
        return v;
    }

    private void sendNow() {
        ChatSession s = KsmApp.get().chat;
        String text = entry.getText().toString();
        if (s == null || text.trim().isEmpty() || s.isBusy()) {
            return;
        }
        if (s.send(text)) {
            entry.setText("");
        }
    }

    @Override
    public void onStart() {
        super.onStart();
        ChatSession s = KsmApp.get().chat;
        if (s != null) {
            s.addListener(this);
        }
        list.removeAllViews();
        shown = 0;
        refresh();
        takeSharedText();
    }

    @Override
    public void onHiddenChanged(boolean hidden) {
        super.onHiddenChanged(hidden);
        if (!hidden) {
            takeSharedText();
        }
    }

    /** A20: text shared to the app from another app lands in the input box (not sent; the owner presses SEND). */
    private void takeSharedText() {
        String t = KsmApp.get().pendingChatText;
        if (t != null && entry != null) {
            KsmApp.get().pendingChatText = null;
            entry.setText(t);
            entry.setSelection(entry.getText().length());
        }
    }

    @Override
    public void onStop() {
        ChatSession s = KsmApp.get().chat;
        if (s != null) {
            s.removeListener(this);
        }
        super.onStop();
    }

    @Override
    public void onChatChanged() {
        View v = getView();
        if (v != null) {
            v.post(new Runnable() {
                @Override
                public void run() {
                    refresh();
                }
            });
        }
    }

    private void refresh() {
        if (list == null) {
            return;
        }
        ChatSession s = KsmApp.get().chat;
        if (s == null) {
            note.setVisibility(View.VISIBLE);
            note.setText("The AI chat is not available (prompt templates could not be loaded).");
            send.setEnabled(false);
            return;
        }
        if (s.count() < shown) {                              // the list was never shortened, but be safe
            list.removeAllViews();
            shown = 0;
        }
        for (Map<String, String> m : s.messagesFrom(shown)) {
            list.addView(bubble(m.get("role"), m.get("text")));
            shown++;
        }
        boolean ready = s.available();
        note.setVisibility(ready ? View.GONE : View.VISIBLE);
        note.setText("Add your Groq API key in Settings to use the AI chat.");
        boolean busy = s.isBusy();
        send.setEnabled(ready && !busy);
        entry.setEnabled(ready && !busy);
        scroll.post(new Runnable() {
            @Override
            public void run() {
                scroll.fullScroll(View.FOCUS_DOWN);
            }
        });
    }

    private TextView bubble(String role, String text) {
        TextView t = new TextView(requireContext());
        t.setText(text);
        t.setTextIsSelectable(true);
        t.setPadding(0, 6, 0, 6);
        t.setTextSize(role.equals("helper") ? 11 : 14);
        if (role.equals("system")) {
            t.setTypeface(null, Typeface.ITALIC);
            t.setAlpha(0.75f);
        } else if (role.equals("helper")) {
            t.setTypeface(Typeface.MONOSPACE);
            t.setAlpha(0.6f);
        } else if (role.equals("user")) {
            t.setTypeface(null, Typeface.BOLD);
        }
        return t;
    }
}
