package f7;

import android.os.Parcel;
import android.os.Parcelable;

/** Default ROM configuration parcel for the pinned melonDS release. */
public final class c implements Parcelable {
    public static final Creator<c> CREATOR = new Creator<c>() {
        @Override public c createFromParcel(Parcel in) {
            in.readInt();
            in.readInt();
            in.readString();
            in.readParcelable(c.class.getClassLoader());
            in.readString();
            return new c();
        }
        @Override public c[] newArray(int size) { return new c[size]; }
    };
    @Override public void writeToParcel(Parcel out, int flags) {
        out.writeInt(0); // Default console.
        out.writeInt(0); // Default microphone.
        out.writeString(null); // Use the emulator's current layout.
        out.writeParcelable(new d(), flags);
        out.writeString(null);
    }
    @Override public int describeContents() { return 0; }
}
