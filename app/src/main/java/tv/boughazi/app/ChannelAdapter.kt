package tv.boughazi.app

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.CoroutineScope

/** Lista de canales: tarjeta con el logo y, al lado, nombre y país. */
class ChannelAdapter(
    private val scope: CoroutineScope,
    private val channels: List<Channel>,
    private val title: (Int, Channel) -> String,
    private val onLongSelect: (Int) -> Unit,
    private val onSelect: (Int) -> Unit
) : RecyclerView.Adapter<ChannelAdapter.Holder>() {

    class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val logo: ImageView = view.findViewById(R.id.channel_logo)
        val name: TextView = view.findViewById(R.id.channel_name)
        val country: TextView = view.findViewById(R.id.channel_country)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
        Holder(LayoutInflater.from(parent.context).inflate(R.layout.item_channel, parent, false))

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val channel = channels[position]
        holder.name.text = title(position, channel)
        holder.country.text = channel.category
        ImageLoader.load(scope, channel.logoUrl, holder.logo)
        holder.itemView.setOnClickListener { onSelect(position) }
        holder.itemView.setOnLongClickListener {
            onLongSelect(position)
            true
        }
    }

    override fun getItemCount(): Int = channels.size
}
