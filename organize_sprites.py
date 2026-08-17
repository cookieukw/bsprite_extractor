import os
import shutil

src_dir = "extracted_sprites"

if not os.path.exists(src_dir):
    print("Pasta extracted_sprites não encontrada.")
    exit(1)

for filename in os.listdir(src_dir):
    if not filename.endswith(".png"):
        continue

    # Example name: o_sec0_f83_p0.png
    parts = filename.replace(".png", "").split("_")
    
    #the base file can have several underscores, but the end is always _secX_fY_pZ
    #let's find where "_sec" starts
    try:
        sec_idx = next(i for i, part in enumerate(parts) if part.startswith("sec"))
    except StopIteration:
        continue
        
    prefix = "_".join(parts[:sec_idx])
    palette_part = parts[-1] # Must be something like p0, p1, p2
    
    #create the destination folder: extracted_sprites/prefixo/paleta
    dest_dir = os.path.join(src_dir, prefix, palette_part)
    os.makedirs(dest_dir, exist_ok=True)
    
    #move the file
    src_path = os.path.join(src_dir, filename)
    dest_path = os.path.join(dest_dir, filename)
    shutil.move(src_path, dest_path)

print("Sprites organizados com sucesso!")
