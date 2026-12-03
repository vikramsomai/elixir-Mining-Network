package network.lynx.app;

import android.view.View;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.card.MaterialCardView;
import com.lelloman.identicon.view.ClassicIdenticonView;

public class LeaderBoardViewHolder extends RecyclerView.ViewHolder {
    ImageView medalImage, profilePic;
    TextView coins, username, rank, subtitle;
    ClassicIdenticonView imageView;
    MaterialCardView itemCard;

    public LeaderBoardViewHolder(@NonNull View itemView) {
        super(itemView);
        imageView = itemView.findViewById(R.id.lead_img);
        profilePic = itemView.findViewById(R.id.profilePic);
        medalImage = itemView.findViewById(R.id.medal_image);
        coins = itemView.findViewById(R.id.lead_coins);
        username = itemView.findViewById(R.id.lead_username);
        rank = itemView.findViewById(R.id.lead_rank);
        itemCard = itemView.findViewById(R.id.itemCard);
        subtitle = itemView.findViewById(R.id.lead_subtitle);
    }
}
