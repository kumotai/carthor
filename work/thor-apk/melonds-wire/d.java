package f7;

import android.os.Parcel;
import android.os.Parcelable;

/** Empty GBA slot parcel required by the default ROM configuration. */
public final class d implements Parcelable {
    public static final Creator<d> CREATOR = new Creator<d>() {
        @Override public d createFromParcel(Parcel in) {
            in.readInt();
            return new d();
        }
        @Override public d[] newArray(int size) { return new d[size]; }
    };
    @Override public void writeToParcel(Parcel out, int flags) { out.writeInt(0); }
    @Override public int describeContents() { return 0; }
}
