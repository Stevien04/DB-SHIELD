"""Package the complete project without secrets, dependencies, databases or build caches."""
from pathlib import Path
import argparse
import zipfile

def package(root: Path, output: Path):
    root=root.resolve()
    output=output.resolve()
    excluded={'node_modules','target','.git','.idea','__pycache__','.pytest_cache','.build-cache'}
    count=0
    with zipfile.ZipFile(output,'w',zipfile.ZIP_DEFLATED) as archive:
        for path in sorted(root.rglob('*')):
            if not path.is_file() or path.resolve()==output:continue
            relative=path.relative_to(root)
            if excluded.intersection(relative.parts):continue
            if path.name=='.env' or path.name.startswith('.env.') and path.name not in ('.env.example','.env.production'):continue
            if path.suffix in ('.zip','.log','.pyc') or path.name.endswith(('.mv.db','.trace.db')):continue
            archive.write(path,Path('DB-Shield-Final')/relative);count+=1
    with zipfile.ZipFile(output) as archive:
        invalid=archive.testzip()
        if invalid:raise RuntimeError('ZIP corrupto: '+invalid)
    print(f'{count} archivos empaquetados: {output}')
if __name__=='__main__':
    parser=argparse.ArgumentParser()
    parser.add_argument('--output',type=Path,default=Path(__file__).resolve().parent.parent/'DB-Shield-Final.zip')
    args=parser.parse_args()
    package(Path(__file__).resolve().parent,args.output)
