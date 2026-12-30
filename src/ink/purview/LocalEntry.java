package ink.purview;

// Document IDs are opaque. Only use a path-like suffix for a missing label.
final class LocalEntry implements Comparable<LocalEntry> {
    final String id,name;
    final boolean folder;
    LocalEntry(String id,String display){this(id,display,false);}
    LocalEntry(String id,String display,boolean folder){
        this.folder=folder;
        this.id=id;
        String path=id==null?"":id;
        String fallback=path.substring(Math.max(path.lastIndexOf('/'),path.lastIndexOf(':'))+1);
        name=display!=null&&!display.isEmpty()?display:fallback.isEmpty()?"PureRef 地图":fallback;
    }
    boolean pur(){return name.regionMatches(true,name.length()-4,".pur",0,4);}
    public int compareTo(LocalEntry other){
        if(folder!=other.folder)return folder?-1:1;
        if(pur()!=other.pur())return pur()?-1:1;
        return name.compareToIgnoreCase(other.name);
    }
}
