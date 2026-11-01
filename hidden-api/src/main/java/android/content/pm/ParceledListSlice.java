package android.content.pm;

import android.annotation.SuppressLint;
import android.os.Parcel;
import android.os.Parcelable;

import androidx.annotation.NonNull;

import java.util.List;

@SuppressLint("ParcelCreator")
public class ParceledListSlice<T extends Parcelable> implements Parcelable {

    public ParceledListSlice(List<T> list) {
        throw new RuntimeException("Stub!");
    }

    @Override
    public int describeContents() {
        throw new RuntimeException("Stub!");
    }

    @Override
    public void writeToParcel(@NonNull Parcel parcel, int i) {
        throw new RuntimeException("Stub!");
    }
}
