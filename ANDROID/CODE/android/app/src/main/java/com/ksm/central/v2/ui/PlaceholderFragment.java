package com.ksm.central.v2.ui;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;

import com.ksm.central.v2.R;

/** An empty screen that names the phase which builds it. Replaced one by one (A4, A9, A11, A12, A16, A19). */
public class PlaceholderFragment extends Fragment {
    private static final String ARG_TITLE = "title";
    private static final String ARG_PHASE = "phase";

    public static PlaceholderFragment newInstance(String title, String phase) {
        PlaceholderFragment f = new PlaceholderFragment();
        Bundle b = new Bundle();
        b.putString(ARG_TITLE, title);
        b.putString(ARG_PHASE, phase);
        f.setArguments(b);
        return f;
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle state) {
        View v = inflater.inflate(R.layout.fragment_placeholder, container, false);
        Bundle a = getArguments();
        String title = a == null ? "" : a.getString(ARG_TITLE, "");
        String phase = a == null ? "" : a.getString(ARG_PHASE, "");
        ((TextView) v.findViewById(R.id.placeholderTitle)).setText(title);
        ((TextView) v.findViewById(R.id.placeholderNote)).setText(getString(R.string.coming_in, phase));
        return v;
    }
}
