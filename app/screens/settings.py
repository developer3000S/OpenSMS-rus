from kivymd.uix.boxlayout import MDBoxLayout
from kivymd.uix.scrollview import MDScrollView
from kivymd.uix.gridlayout import MDGridLayout
from kivymd.uix.button import MDButton, MDButtonIcon, MDButtonText
from kivymd.uix.textfield import MDTextField, MDTextFieldTrailingIcon
from kivymd.uix.list import MDListItem

from kivy.lang import Builder
from kivy.uix.widget import Widget
from kivy.properties import StringProperty, NumericProperty, ObjectProperty, ColorProperty
from kivy.metrics import dp, sp
from kivy.utils import platform

Builder.load_string('''

<ApiKeyTxtbox>:
    mode: "outlined"
    readonly: True
    #MDTextFieldTrailingIcon:
    #    icon: "content-copy"
    #    on_release: app.copy_api_key()

<SettingsBox>:
    orientation: "vertical"

    MDBoxLayout:
        orientation: "horizontal"
        adaptive_height: True
        adaptive_width: True
        spacing: dp(2)
        pos_hint: {"center_x": .5}

        MDButton:
            theme_bg_color: "Custom"
            md_bg_color: "green"
            on_release: app.save_settings(self)
            MDButtonIcon:
                icon: "floppy"
                color: "white"
            MDButtonText:
                text: "Сохранить"
                color: "white"

        MDButton:
            theme_bg_color: "Custom"
            md_bg_color: "black"
            on_release: app.reset_settings(self)
            MDButtonIcon:
                icon: "undo"
                color: "white"
            MDButtonText:
                text: "Сбросить"
                color: "white"

    MDScrollView:
        do_scroll_x: False

        MDBoxLayout:
            id: main_scroll_bx
            orientation: "vertical"
            adaptive_height: True

            MDListItem:
                MDListItemLeadingIcon:
                    icon: "rocket-launch"
                MDListItemHeadlineText:
                    text: "Автозапуск API-сервера"
                MDListItemSupportingText:
                    text: "Запускается при запуске приложения"
                #MDListItemTertiaryText:
                #    text: "Tertiary text"
                MDSwitch:
                    id: auto_start_sw
                    pos_hint: {"center_y": 0.5}
                    icon_active: "check"
                    icon_inactive: "close"
                    icon_active_color: "green"
                    track_color_active: "green"
                    #active: True
                    on_release: app.save_settings(self, "switch")

            MDListItem:
                MDListItemLeadingIcon:
                    icon: "server-network"
                MDListItemHeadlineText:
                    text: "Номер порта"
                MDListItemSupportingText:
                    text: "(1025 - 65535)"
                MDListItemTertiaryText:
                    text: "Перезапустите сервер"
                MDTextField:
                    id: port_no_inp
                    mode: "outlined"
                    input_filter: 'int'

            MDListItem:
                MDListItemLeadingIcon:
                    icon: "key"
                MDListItemHeadlineText:
                    text: "API-ключ"
                MDListItemSupportingText:
                    text: "Создать новый API-ключ"
                MDListItemTertiaryText:
                    text: "Старый ключ перестанет работать"
                MDFabButton:
                    icon: "autorenew"
                    style: "small"
                    theme_bg_color: "Custom"
                    md_bg_color: "orange"
                    pos_hint: {'center_y': 0.5}
                    on_release: app.new_api_key_pop()

''')

class SettingsBox(MDBoxLayout):
    pass

class ApiKeyTxtbox(MDTextField):
    pass
