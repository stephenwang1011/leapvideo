package com.leapvideo.player;

import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import android.os.*;
import android.os.storage.*;
import android.provider.DocumentsContract;
import java.io.*;
import java.util.*;

/** Read-only metadata discovery. The OS mounts volumes; this class only indexes accessible directories. */
final class RecordingStore {
    static final String[] KEYS={"library.root","library.drive","library.sentinel"};
    record Result(List<Recording> clips,int sources,int errors,boolean limited) {}
    private final Context context;
    private final SharedPreferences prefs;
    private final Map<String,Recording> clips=new LinkedHashMap<>();
    private final Set<String> visited=new HashSet<>();
    private int sources, errors, checked;
    private boolean limited;

    RecordingStore(Context context,SharedPreferences prefs) { this.context=context; this.prefs=prefs; }

    Result scan() throws IOException {
        for(int i=0;i<KEYS.length;i++) {
            String value=prefs.getString(KEYS[i],"");
            if(value.isEmpty()) continue;
            try {
                Uri tree=Uri.parse(value); String id=DocumentsContract.getTreeDocumentId(tree);
                String name=documentName(tree,id);
                int kind=i==0 ? Recording.kind(name) : i-1;
                if(kind>=0) { sources++; walkTree(tree,id,name,kind,0); }
                else findTreeRoots(tree,id,0);
            } catch(SecurityException | IllegalArgumentException | IOException error) {
                if(Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
                errors++;
            }
        }
        Set<File> roots=new LinkedHashSet<>();
        StorageManager manager=context.getSystemService(StorageManager.class);
        if(manager!=null && Build.VERSION.SDK_INT>=30) for(StorageVolume volume:manager.getStorageVolumes()) {
            File root=volume.getDirectory(); if(root!=null) roots.add(root);
        }
        // Older vehicle Android builds expose removable roots through app-specific external paths.
        for(File file:context.getExternalFilesDirs(null)) if(file!=null) {
            File root=file;
            for(int i=0;i<4 && root!=null;i++) root=root.getParentFile();
            if(root!=null) roots.add(root);
        }
        File[] storage=new File("/storage").listFiles();
        if(storage!=null) for(File root:storage) if(!root.getName().equals("self") && !root.getName().equals("emulated")) roots.add(root);
        for(File root:roots) {
            check();
            File[] children=root.listFiles(); if(children==null) continue;
            for(File child:children) {
                int kind=Recording.kind(child.getName());
                if(kind>=0 && child.isDirectory()) {
                    try { sources++; walkFile(child,child.getCanonicalPath(),kind,0); }
                    catch(SecurityException | IOException error) {
                        check(); errors++;
                    }
                }
            }
        }
        List<Recording> sorted=new ArrayList<>(clips.values()); sorted.sort(Recording.NEWEST);
        return new Result(sorted,sources,errors,limited);
    }

    private void check() throws InterruptedIOException {
        if(Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
    }
    private boolean visit(String key,int depth) throws InterruptedIOException {
        check();
        if(depth>12 || checked>=100000) { limited=true; return false; }
        checked++; return visited.add(key);
    }
    private void walkFile(File dir,String root,int kind,int depth) throws IOException {
        String path=dir.getCanonicalPath();
        if(!path.equals(root) && !path.startsWith(root+File.separator)) return;
        if(!visit("file:"+path,depth)) return;
        File[] children=dir.listFiles(); if(children==null) { errors++; return; }
        for(File child:children) {
            check();
            if(checked++>=100000) { limited=true; return; }
            if(child.isDirectory()) walkFile(child,root,kind,depth+1);
            else if(child.isFile() && Recording.supported(child.getName()) && child.length()>0) {
                String canonical=child.getCanonicalPath();
                if(!canonical.startsWith(root+File.separator)) continue;
                clips.putIfAbsent(canonical,new Recording(Uri.fromFile(child).toString(),child.getName(),path,kind,child.length(),child.lastModified()));
            }
        }
    }

    private static final String[] COLUMNS={DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,DocumentsContract.Document.COLUMN_LAST_MODIFIED};
    private String documentName(Uri tree,String id) throws IOException {
        Uri doc=DocumentsContract.buildDocumentUriUsingTree(tree,id);
        try(Cursor cursor=context.getContentResolver().query(doc,COLUMNS,null,null,null)) {
            if(cursor==null || !cursor.moveToFirst()) throw new IOException("目录不可用");
            return cursor.getString(1);
        }
    }
    private void findTreeRoots(Uri tree,String id,int depth) throws IOException {
        if(depth>2 || !visit(tree.getAuthority()+":"+id,depth)) return;
        try(Cursor cursor=children(tree,id)) {
            if(cursor==null) { errors++; return; }
            while(cursor.moveToNext()) {
                check();
                if(checked++>=100000) { limited=true; return; }
                if(!DocumentsContract.Document.MIME_TYPE_DIR.equals(cursor.getString(2))) continue;
                String name=cursor.getString(1), child=cursor.getString(0);
                int kind=Recording.kind(name);
                if(kind>=0) { sources++; walkTree(tree,child,name,kind,0); }
                else if(depth<2) findTreeRoots(tree,child,depth+1);
            }
        }
    }
    private Cursor children(Uri tree,String id) {
        return context.getContentResolver().query(DocumentsContract.buildChildDocumentsUriUsingTree(tree,id),COLUMNS,null,null,null);
    }
    private void walkTree(Uri tree,String id,String path,int kind,int depth) throws IOException {
        if(!visit(tree.getAuthority()+":"+id,depth)) return;
        try(Cursor cursor=children(tree,id)) {
            if(cursor==null) { errors++; return; }
            while(cursor.moveToNext()) {
                check();
                if(checked++>=100000) { limited=true; return; }
                String child=cursor.getString(0), name=cursor.getString(1);
                if(DocumentsContract.Document.MIME_TYPE_DIR.equals(cursor.getString(2))) walkTree(tree,child,path+"/"+name,kind,depth+1);
                else if(Recording.supported(name) && !cursor.isNull(3) && cursor.getLong(3)>0) {
                    Uri uri=DocumentsContract.buildDocumentUriUsingTree(tree,child);
                    String key=tree.getAuthority()+":"+child;
                    // Unify SAF and direct-path discoveries of the same external-storage document.
                    if("com.android.externalstorage.documents".equals(tree.getAuthority()) && child.contains(":")) {
                        String[] parts=child.split(":",2);
                        key=new File("primary".equals(parts[0]) ? Environment.getExternalStorageDirectory() : new File("/storage",parts[0]),parts[1]).getCanonicalPath();
                    }
                    clips.putIfAbsent(key,new Recording(uri.toString(),name,path,kind,cursor.getLong(3),cursor.isNull(4) ? 0 : cursor.getLong(4)));
                }
            }
        }
    }
}
