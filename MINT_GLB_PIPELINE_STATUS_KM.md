# Hh Mint GLB — កំណែបង្ហាញក្នុង game

- GitHub Actions ទាញ Catalog និង GLB មុន Gradle build (retry 5 ដង, timeout 90 វិនាទី)។
- Script ជ្រើសឡានយ៉ាងច្រើន 2 ម៉ូដែលក្នុងមួយប្រភេទ (sedan, suv, pickup, tuk-tuk, moto, bus, truck) មនុស្សរហូត 10 និងដើមឈើ (optional) រហូត 6។
- Game អាន `manifest.json` ហើយ parse GLB ដោយខ្លួនឯង (`GlbModel.kt`) បន្ទាប់មកគូរមនុស្ស ឡាន ដើមឈើ ជំនួសម៉ូដែលចាស់។
- ម៉ូដែលចាស់ (procedural) ប្រើតែពេល GLB load បរាជ័យ។
- មើល log ក្នុង logcat tag `PPDriveRenderer` ជួរដែលចាប់ផ្តើមដោយ `GLB:`។
- ត្រូវពិនិត្យអាជ្ញាបណ្ណម៉ូដែលនីមួយៗ មុនចែកចាយ។
