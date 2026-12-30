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

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** 文档列表适配器：封面 + 标题 + 页数/时间。 */
public class DocAdapter extends RecyclerView.Adapter<DocAdapter.VH> {

    public interface Listener {
        void onOpen(DocStore.Doc doc);
        void onMenu(DocStore.Doc doc);
    }

    private final List<DocStore.Doc> items = new ArrayList<>();
    private final Listener listener;
    private static final ExecutorService THUMB_EXEC = Executors.newFixedThreadPool(2);
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    public DocAdapter(Listener l) {
        this.listener = l;
    }

    public void submit(List<DocStore.Doc> docs) {
        items.clear();
        items.addAll(docs);
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View v = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_doc, parent, false);
        return new VH(v);
    }

    @Override
    public void onBindViewHolder(@NonNull VH h, int position) {
        DocStore.Doc d = items.get(position);
        h.title.setText(d.title);
        h.sub.setText(d.pages.size() + " 页 · " + d.dateLabel());
        h.cover.setTag(d.id);
        h.cover.setImageBitmap(null);
        final String tag = d.id;
        final java.io.File cover = d.cover();
        if (cover != null) {
            THUMB_EXEC.execute(() -> {
                Bitmap b = ImageUtil.decodeFile(cover.getAbsolutePath(), 520);
                MAIN.post(() -> {
                    if (tag.equals(h.cover.getTag())) h.cover.setImageBitmap(b);
                    else if (b != null) b.recycle();
                });
            });
        }
        Ui.press(h.itemView);
        h.itemView.setOnClickListener(v -> {
            int p = h.getBindingAdapterPosition();
            if (p >= 0 && listener != null) listener.onOpen(items.get(p));
        });
        h.itemView.setOnLongClickListener(v -> {
            int p = h.getBindingAdapterPosition();
            if (p >= 0 && listener != null) listener.onMenu(items.get(p));
            return true;
        });
        // 封面单独设了长按监听后会消费触摸，必须同时给点击监听，否则点封面打不开文档
        h.cover.setOnClickListener(v -> {
            int p = h.getBindingAdapterPosition();
            if (p >= 0 && listener != null) listener.onOpen(items.get(p));
        });
        h.cover.setOnLongClickListener(v -> {
            int p = h.getBindingAdapterPosition();
            if (p >= 0 && listener != null) listener.onMenu(items.get(p));
            return true;
        });
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    static class VH extends RecyclerView.ViewHolder {
        ImageView cover;
        TextView title, sub;

        VH(@NonNull View v) {
            super(v);
            cover = v.findViewById(R.id.docCover);
            title = v.findViewById(R.id.docTitle);
            sub = v.findViewById(R.id.docSub);
        }
    }
}
