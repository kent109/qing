package com.gemform.qing.ui

import android.content.Context
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModelProvider
import androidx.recyclerview.widget.LinearLayoutManager
import com.gemform.qing.activity.BaseActivity
import com.gemform.qing.R
import com.gemform.qing.activity.ThemeSettingActivity
import com.gemform.qing.databinding.FragmentMultiChoiceBinding
import com.gemform.qing.model.Album
import com.gemform.qing.model.Artist
import com.gemform.qing.model.Song
import com.gemform.qing.repository.MusicRepository
import com.gemform.qing.util.sort.PinyinUtil
import com.gemform.qing.viewmodel.MusicViewModel
import com.gemform.qing.viewmodel.MusicViewModelFactory
import com.gemform.qing.viewmodel.PlaylistViewModel
import com.gemform.qing.viewmodel.PlaylistViewModel.PlaylistInfo
import com.gemform.qing.viewmodel.PlaylistViewModelFactory

class MultiChoiceFragment : Fragment(), MultiChoiceFragmentAdapter.OnCheckChangedListener {

    private var _binding: FragmentMultiChoiceBinding? = null
    private val binding get() = _binding!!

    private lateinit var viewModel: MusicViewModel
    private lateinit var playlistViewModel: PlaylistViewModel
    private lateinit var adapter: MultiChoiceFragmentAdapter
    private var selectedIds = mutableSetOf<Long>()
    private var selectedSongIds = mutableSetOf<Long>()
    private var initList: List<Any> = emptyList()
    private var currentFragmentType: Int = 0

    interface OnMultiChoiceActionListener {
        fun onDeleteSelected(selectedSongIds: Set<Long>)
        fun onAddToPlaylist(selectedSongIds: Set<Long>)
        fun onExportSelected(selectedPlaylistIds: Set<Long>)
        fun onCancel()
    }

    private var actionListener: OnMultiChoiceActionListener? = null

    private fun selectAll() {
        selectedIds.clear()
        selectedSongIds.clear()
        for (item in initList) {
            when (item) {
                is Song -> {
                    selectedIds.add(item.id)
                    selectedSongIds.add(item.id)
                }

                is Album -> {
                    selectedIds.add(item.name.hashCode().toLong())
                    selectedSongIds.addAll(item.songList.mapTo(HashSet()) { it.id })
                }

                is PlaylistInfo -> {
                    selectedIds.add(item.id)
                    selectedSongIds.add(item.id)
                }

                is Artist -> {
                    selectedIds.add(item.name.hashCode().toLong())
                    selectedSongIds.addAll(item.songList.mapTo(HashSet()) { it.id })
                }
            }
        }
        val adapter = binding.recyclerView.adapter as? MultiChoiceFragmentAdapter
        adapter?.notifyDataSetChanged()
    }

    private fun unSelectAll() {
        selectedIds.clear()
        selectedSongIds.clear()
        val adapter = binding.recyclerView.adapter as? MultiChoiceFragmentAdapter
        adapter?.notifyDataSetChanged()
    }

    private fun updateSelectUI(allSelected: Boolean) {
        if (allSelected) {
            binding.tvSelectAll.tag = '1'
            binding.tvSelectAll.text = getString(R.string.deselect_all)
        } else {
            binding.tvSelectAll.tag = null
            binding.tvSelectAll.text = getString(R.string.select_all)
        }
        binding.tvSelectedCount.text = getString(R.string.selected_count, selectedIds.size)
    }

    private fun updateButtonStatus(enabled: Boolean) {
        binding.ivDelete.isEnabled = enabled
        binding.ivDelete.alpha = if (enabled) 1.0f else 0.5f
        binding.ivAddToPlaylist.isEnabled = enabled
        binding.ivAddToPlaylist.alpha = if (enabled) 1.0f else 0.5f
        binding.ivExport.isEnabled = enabled
        binding.ivExport.alpha = if (enabled) 1.0f else 0.5f
    }

    /**
     * 批量导出进行中置灰导出按钮 / 结束后恢复（由宿主 Activity 调用）
     */
    fun setExportButtonsEnabled(enabled: Boolean) {
        binding.ivExport.isEnabled = enabled
        binding.ivExport.alpha = if (enabled) 1.0f else 0.5f
    }

    /**
     * 双击搜索框时滚动到顶部（由宿主 Activity 调用）
     */
    fun scrollToTop() {
        val layoutManager = binding.recyclerView.layoutManager as? LinearLayoutManager
        if (layoutManager != null && layoutManager.itemCount > 0) {
            binding.recyclerView.smoothScrollToPosition(0)
        }
    }

    fun getClickView(): View {
        return binding.topButtonsLayout
    }

    override fun onAttach(context: Context) {
        super.onAttach(context)
        arguments?.let {
            this.currentFragmentType = requireArguments().getInt("type")
        }
        if (context is OnMultiChoiceActionListener) {
            this.actionListener = context
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View {
        _binding = FragmentMultiChoiceBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        setupViewModel()
        setupRecyclerView()
        setViewModelData()
        initList = getCurrentList()
        updateSelectUI(false)
        initButtonLayout()
        refreshBottomPanelStyle()
    }

    override fun onResume() {
        super.onResume()
        refreshBottomPanelStyle()
    }

    private fun setupViewModel() {
        val repository = MusicRepository(requireContext())
        val factory = MusicViewModelFactory(repository, requireContext())
        viewModel = ViewModelProvider(requireActivity(), factory)[MusicViewModel::class.java]

        val playlistFactory = PlaylistViewModelFactory(repository, requireActivity().application)
        playlistViewModel =
            ViewModelProvider(requireActivity(), playlistFactory)[PlaylistViewModel::class.java]
    }

    private fun setViewModelData() {
        when (currentFragmentType) {
            0 -> adapter.submitList(viewModel.allSongs.value)
            1 -> adapter.submitList(getArtistList())
            2 -> adapter.submitList(viewModel.albums.value)
            3 -> {
                adapter.submitList(playlistViewModel.playlists.value)
            }
        }
    }

    private fun setupRecyclerView() {
        adapter = MultiChoiceFragmentAdapter(selectedIds, selectedSongIds, currentFragmentType)
        adapter.isCassetteMode = ThemeSettingActivity.resolveIconMode(requireContext()) == ThemeSettingActivity.SONG_ICON_MODE_CASSETTE
        adapter.setOnCheckChangedListener(this)
        binding.recyclerView.apply {
            layoutManager = LinearLayoutManager(requireContext())
            adapter = this@MultiChoiceFragment.adapter
        }
    }

    private fun initButtonLayout() {
        binding.tvCancel.setOnClickListener {
            actionListener?.onCancel()
        }

        binding.tvSelectAll.setOnClickListener {
            val tag = binding.tvSelectAll.tag
            if (tag == null) {
                selectAll()
                updateSelectUI(true)
                updateButtonStatus(true)
            } else {
                unSelectAll()
                binding.tvSelectAll.tag = null
                updateSelectUI(false)
                updateButtonStatus(false)
            }
        }

        binding.ivDelete.isEnabled = false
        binding.ivDelete.setOnClickListener {
            actionListener?.onDeleteSelected(selectedSongIds)
        }

        binding.ivAddToPlaylist.isEnabled = false
        binding.ivAddToPlaylist.setOnClickListener {
            actionListener?.onAddToPlaylist(selectedSongIds)
        }

        binding.ivExport.isEnabled = false
        binding.ivExport.setOnClickListener {
            // type=3 时 selectedSongIds 即选中的歌单 id 集合
            actionListener?.onExportSelected(selectedSongIds)
        }

        when (currentFragmentType) {
            1, 2 -> {
                binding.flDelete.visibility = View.GONE
                binding.flExport.visibility = View.GONE
            }
            3 -> binding.flAddToPlaylist.visibility = View.GONE
            else -> binding.flExport.visibility = View.GONE
        }
    }

    private fun refreshBottomPanelStyle() {
        ThemeSettingActivity.applyBottomPanelStyle(
            binding.actionButtonsLayout,
            binding.actionButtonsContent,
            ThemeSettingActivity.resolveBottomPanelMode(requireContext()),
            0
        )
        (activity as? BaseActivity)?.applyBottomPanelMargin(binding.actionButtonsLayout)
    }

    private fun getArtistList(): List<Artist> {
        val songs = viewModel.allSongs.value ?: emptyList()
        val artistMap = mutableMapOf<String, Artist>()
        for (song in songs) {
            val key = song.artist.lowercase()
            // 获取或创建 Artist，并添加歌曲
            val artist = artistMap.getOrPut(key) {
                // 只有在 map 中不存在该 key 时才会执行这里
                Artist(song.artist, PinyinUtil.getPinyinString(song.artist), 0, mutableListOf())
            }
            // 直接将当前歌曲加入列表
            artist.songList.add(song)
            // 增加计数
            artist.songCount++
        }
        return artistMap.values.toList().sortedBy { it.pinyinName }
    }

    private fun getCurrentList(): List<Any> {
        return when (currentFragmentType) {
            0 -> viewModel.allSongs.value ?: emptyList()
            1 -> getArtistList()
            2 -> viewModel.albums.value ?: emptyList()
            3 -> playlistViewModel.playlists.value ?: emptyList()
            else -> emptyList()
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        binding.recyclerView.adapter = null
        _binding = null
    }

    override fun onCheckChanged() {
        updateButtonStatus(selectedIds.isNotEmpty())
        updateSelectUI(selectedIds.size >= initList.size)
    }
}
