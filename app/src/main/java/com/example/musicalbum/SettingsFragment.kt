package com.example.musicalbum

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Switch
import androidx.fragment.app.Fragment

class SettingsFragment : Fragment() {

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val view = inflater.inflate(R.layout.fragment_settings, container, false)

        view.findViewById<View>(R.id.btnSettingsBack).setOnClickListener {
            parentFragmentManager.popBackStack()
        }

        val switchFreeMedia = view.findViewById<Switch>(R.id.switchFreeMedia)
        switchFreeMedia.isChecked = SettingsManager.isFreeMediaEnabled(requireContext())
        switchFreeMedia.setOnCheckedChangeListener { _, isChecked ->
            SettingsManager.setFreeMediaEnabled(requireContext(), isChecked)
        }

        val switchFreeMusic = view.findViewById<Switch>(R.id.switchFreeMusic)
        switchFreeMusic.isChecked = SettingsManager.isFreeMusicEnabled(requireContext())
        switchFreeMusic.setOnCheckedChangeListener { _, isChecked ->
            SettingsManager.setFreeMusicEnabled(requireContext(), isChecked)
        }

        return view
    }
}
