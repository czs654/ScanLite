package com.czs.scanlite;

import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class PageAdapter extends RecyclerView.Adapter<PageAdapter.VH> {

    public interface Listener {
        void onDelete(int position);
        void onOpen(int position);
    }

    private final List<File> items = new ArrayList<>();
    private final Listener listener;

    private static final ExecutorService THUMB_EXEC = Executors.newFixedThreadPool(2);
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    public PageAdapter(Listener l) {
        this.listener = l;
    }

    public void submit(List<File> files) {
        items.clear();
        items.addAll(files);
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View v = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_page, parent, false);
        VH h = new VH(v);
        Ui.press(h.delete);
        Ui.press(h.image);
        return h;
    }

    @Override
    public void onBindViewHolder(@NonNull VH h, int position) {
        File f = items.get(position);
        int pos = h.getBindingAdapterPosition();
        h.index.setText(String.valueOf(position + 1));
        h.image.setTag(f.getAbsolutePath());
        h.image.setImageBitmap(null);
        final String tag = f.getAbsolutePath();
        THUMB_EXEC.execute(() -> {
            Bitmap b = ImageUtil.decodeFile(tag, 560);
            MAIN.post(() -> {
                if (tag.equals(h.image.getTag())) {
                    h.image.setImageBitmap(b);
                } else if (b != null) {
                    b.recycle();
                }
            });
        });
        h.delete.setOnClickListener(v -> {
            int p = h.getBindingAdapterPosition();
            if (p >= 0 && listener != null) listener.onDelete(p);
        });
        h.image.setOnClickListener(v -> {
            int p = h.getBindingAdapterPosition();
            if (p >= 0 && listener != null) listener.onOpen(p);
        });
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    static class VH extends RecyclerView.ViewHolder {
        ImageView image;
        TextView delete, index;

        VH(@NonNull View v) {
            super(v);
            image = v.findViewById(R.id.pageImage);
            delete = v.findViewById(R.id.pageDelete);
            index = v.findViewById(R.id.pageIndex);
        }
    }
}
