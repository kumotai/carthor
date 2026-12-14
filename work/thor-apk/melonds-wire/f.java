package f7;

import android.os.Parcel;
import android.os.Parcelable;

/** ROM parcel for the pinned, obfuscated melonDS Beta 1.10.0 GH APK. */
public final class f implements Parcelable {
    private final String fileName, uri, parent;
    public static final Creator<f> CREATOR = new Creator<f>() {
        @Override public f createFromParcel(Parcel in) {
            in.readString();
            in.readString();
            String file = in.readString();
            String rom = in.readString();
            String tree = in.readString();
            in.readLong();
            in.readParcelable(f.class.getClassLoader());
            in.readInt();
            in.readString();
            in.readLong();
            return new f(file, rom, tree);
        }
        @Override public f[] newArray(int size) { return new f[size]; }
    };

    public f(String fileName, String uri, String parent) {
        this.fileName = fileName;
        this.uri = uri;
        this.parent = parent;
    }

    @Override public void writeToParcel(Parcel out, int flags) {
        out.writeString(fileName.substring(0, fileName.length() - 4));
        out.writeString("");
        out.writeString(fileName);
        out.writeString(uri);
        out.writeString(parent);
        out.writeLong(-1);
        out.writeParcelable(new c(), flags);
        out.writeInt(0);
        out.writeString("");
        out.writeLong(0L);
    }

    @Override public int describeContents() { return 0; }
}
