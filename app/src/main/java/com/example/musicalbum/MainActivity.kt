package com.example.musicalbum

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.view.View
import android.widget.ImageView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.viewpager2.adapter.FragmentStateAdapter
import androidx.viewpager2.widget.ViewPager2
import com.google.android.material.tabs.TabLayout
import com.google.android.material.tabs.TabLayoutMediator

// Các Fragment trong ViewPager2 (Ảnh/Video/Nhạc...) không nhận onPause()/onResume() khi
// một fragment khác (Cài đặt, Jamendo, Pixabay...) được mở đè lên qua fragmentContainer —
// đó chỉ là 1 View phủ lên trên chứ không phải điều hướng rời khỏi tab, nên vòng đời
// fragment bên dưới không bị ảnh hưởng. Fragment nào cần biết "người dùng vừa quay lại
// tab này từ 1 màn hình đè lên" (vd. để áp dụng lại cài đặt vừa đổi) thì implement
// interface này — MainActivity sẽ gọi khi back stack rỗng trở lại.
interface OnReturnFromOverlay {
    fun onReturnFromOverlay()
}

class MainActivity : AppCompatActivity() {

    private val PERMISSION_REQUEST = 100
    private lateinit var viewPager: ViewPager2

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        if (hasPermissions()) {
            checkManageStoragePermission()
            setupTabs()
        } else {
            requestNeededPermissions()
        }

        findViewById<ImageView>(R.id.btnTrash).setOnClickListener {
            openTrash()
        }

        findViewById<ImageView>(R.id.btnSearch).setOnClickListener {
            openSearch()
        }

        findViewById<ImageView>(R.id.btnDrive).setOnClickListener {
            openDrive()
        }

        findViewById<ImageView>(R.id.btnSettings).setOnClickListener {
            openSettings()
        }

        // Back stack listener
        supportFragmentManager.addOnBackStackChangedListener {
            val container = findViewById<View>(R.id.fragmentContainer)
            val backToTabs = supportFragmentManager.backStackEntryCount == 0
            container.visibility = if (backToTabs) View.GONE else View.VISIBLE
            if (backToTabs && ::viewPager.isInitialized) {
                // Vừa đóng 1 màn hình đè lên (Cài đặt, Jamendo, Pixabay...) và quay lại
                // tab hiện tại — fragment của tab đó KHÔNG tự onResume() vì nó chưa bao
                // giờ bị pause (fragmentContainer chỉ là 1 View phủ lên trên).
                val current = supportFragmentManager.findFragmentByTag("f${viewPager.currentItem}")
                (current as? OnReturnFromOverlay)?.onReturnFromOverlay()
            }
        }

        // Xử lý nút Back thay cho onBackPressed() deprecated
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (supportFragmentManager.backStackEntryCount > 0) {
                    supportFragmentManager.popBackStack()
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })
    }

    private fun openTrash() {
        val container = findViewById<View>(R.id.fragmentContainer)
        container.visibility = View.VISIBLE
        supportFragmentManager.beginTransaction()
            .setCustomAnimations(
                R.anim.slide_up, R.anim.fade_out,
                R.anim.fade_in, R.anim.slide_down
            )
            .replace(R.id.fragmentContainer, TrashFragment())
            .addToBackStack(null)
            .commit()
    }

    private fun openSearch() {
        val container = findViewById<View>(R.id.fragmentContainer)
        container.visibility = View.VISIBLE
        supportFragmentManager.beginTransaction()
            .setCustomAnimations(
                R.anim.slide_up, R.anim.fade_out,
                R.anim.fade_in, R.anim.slide_down
            )
            .replace(R.id.fragmentContainer, SearchFragment())
            .addToBackStack(null)
            .commit()
    }

    // Không private — DriveBackupHelper cần mở màn Drive giúp người dùng đăng nhập
    // khi họ bấm "Sao lưu" ở tab Ảnh/Video/Nhạc mà chưa kết nối Google Drive.
    fun openDrive() {
        val container = findViewById<View>(R.id.fragmentContainer)
        container.visibility = View.VISIBLE
        supportFragmentManager.beginTransaction()
            .setCustomAnimations(
                R.anim.slide_up, R.anim.fade_out,
                R.anim.fade_in, R.anim.slide_down
            )
            .replace(R.id.fragmentContainer, DriveFragment())
            .addToBackStack(null)
            .commit()
    }

    private fun openSettings() {
        val container = findViewById<View>(R.id.fragmentContainer)
        container.visibility = View.VISIBLE
        supportFragmentManager.beginTransaction()
            .setCustomAnimations(
                R.anim.slide_up, R.anim.fade_out,
                R.anim.fade_in, R.anim.slide_down
            )
            .replace(R.id.fragmentContainer, SettingsFragment())
            .addToBackStack(null)
            .commit()
    }

    private fun hasPermissions(): Boolean {
        return getRequiredPermissions().all {
            ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
        }
    }

    private fun checkManageStoragePermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            if (!Environment.isExternalStorageManager()) {
                try {
                    val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                        data = Uri.parse("package:$packageName")
                    }
                    startActivity(intent)
                } catch (_: Exception) {
                    val intent = Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
                    startActivity(intent)
                }
            }
        }
    }

    private fun getRequiredPermissions(): Array<String> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            arrayOf(
                Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VIDEO,
                Manifest.permission.READ_MEDIA_AUDIO,
                Manifest.permission.POST_NOTIFICATIONS
            )
        } else {
            arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
    }

    private fun requestNeededPermissions() {
        ActivityCompat.requestPermissions(this, getRequiredPermissions(), PERMISSION_REQUEST)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == PERMISSION_REQUEST) {
            if (grantResults.all { it == PackageManager.PERMISSION_GRANTED }) {
                checkManageStoragePermission()
                setupTabs()
            } else {
                Toast.makeText(
                    this,
                    "Ứng dụng cần quyền truy cập bộ nhớ để hiển thị ảnh, video và nhạc.",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun setupTabs() {
        val tabLayout = findViewById<TabLayout>(R.id.tabLayout)
        viewPager = findViewById(R.id.viewPager)

        val adapter = object : FragmentStateAdapter(this) {
            override fun getItemCount() = 5
            override fun createFragment(position: Int): Fragment {
                return when (position) {
                    0 -> PhotosFragment()
                    1 -> AlbumsFragment()
                    2 -> VideoFragment()
                    3 -> MusicFragment()
                    else -> FavoritesFragment()
                }
            }
        }
        viewPager.adapter = adapter

        // Smooth depth page transition
        viewPager.setPageTransformer { page, position ->
            page.apply {
                val absPos = kotlin.math.abs(position)
                alpha = 1f - absPos * 0.3f
                scaleX = 1f - absPos * 0.1f
                scaleY = 1f - absPos * 0.1f
                translationX = -position * width * 0.05f
            }
        }

        TabLayoutMediator(tabLayout, viewPager) { tab, position ->
            tab.text = when (position) {
                0 -> "Ảnh"
                1 -> "Album"
                2 -> "Video"
                3 -> "Nhạc"
                else -> "Yêu thích"
            }
        }.attach()
    }

}
